package eu.kanade.tachiyomi.ui.reader

import androidx.media3.common.ParserException
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.online.HttpSource
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import java.io.IOException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch

@Timeout(10)
class MusicRequestsTest {

    private val page = Page(musicKey = "a")

    private val playerRequest = Request.Builder().url("https://player.invalid/").header("Range", "bytes=5-").build()

    private val musicRequest = Request.Builder().url("https://track.invalid/").header("Referer", "page").build()

    @Test
    fun `sends the source's request with the player's headers`() {
        val sent = CompletableFuture<Request>()
        val source = sourceOf({ musicRequest }) { chain ->
            sent.complete(chain.request())
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body("track".toResponseBody())
                .build()
        }

        source.newMusicCall().result().get().getOrThrow().body.string() shouldBe "track"

        sent.get().url shouldBe musicRequest.url
        sent.get().header("Referer") shouldBe "page"
        sent.get().header("Range") shouldBe "bytes=5-"
    }

    @Test
    fun `a source that fails to build the request fails the call`() {
        val error = IllegalStateException("no request")

        val failure = sourceOf({ throw error }).newMusicCall().result().get().exceptionOrNull()

        failure.shouldBeInstanceOf<IOException>()
        generateSequence<Throwable>(failure) { it.cause }.last().message shouldBe "no request"
    }

    @Test
    fun `a source that throws an error fails the call`() {
        val failure = sourceOf({ throw NoSuchMethodError() }).newMusicCall().result().get().exceptionOrNull()

        failure.shouldBeInstanceOf<IOException>()
    }

    @Test
    fun `canceling stops the source from building the request`() {
        val building = CompletableDeferred<Unit>()
        val stopped = CountDownLatch(1)
        val source = sourceOf({
            building.complete(Unit)
            try {
                awaitCancellation()
            } finally {
                stopped.countDown()
            }
        })
        val call = source.newMusicCall()
        val result = call.result()
        while (!building.isCompleted) Thread.sleep(1)

        call.cancel()

        stopped.await()
        call.isCanceled() shouldBe true
        result.get().exceptionOrNull().shouldBeInstanceOf<IOException>()
    }

    @Test
    fun `canceling reaches the call being sent`() {
        val sending = CountDownLatch(1)
        val source = sourceOf({ musicRequest }) { chain ->
            sending.countDown()
            while (!chain.call().isCanceled()) Thread.sleep(1)
            throw IOException("Canceled")
        }
        val call = source.newMusicCall()
        val result = call.result()
        sending.await()

        call.cancel()

        result.get().exceptionOrNull().shouldBeInstanceOf<IOException>()
    }

    @Test
    fun `only a response that can't be parsed is a parse error`() {
        var parseErrors = 0
        val listener = ParseErrorListener { parseErrors++ }
        fun fail(error: IOException) = listener.onLoadError(0, null, mockk(), mockk(), error, true)

        fail(IOException("timeout"))
        parseErrors shouldBe 0
        fail(ParserException.createForUnsupportedContainerFeature("not a track"))
        parseErrors shouldBe 1
    }

    private fun sourceOf(
        request: suspend () -> Request,
        interceptor: Interceptor = Interceptor { error("Nothing should be sent") },
    ) = mockk<HttpSource> {
        every { client } returns OkHttpClient.Builder().addInterceptor(interceptor).build()
        coEvery { getMusicRequest(page) } coAnswers { request() }
    }

    private fun HttpSource.newMusicCall() = musicCallFactory(page).newCall(playerRequest)

    private fun Call.result(): CompletableFuture<Result<Response>> {
        val result = CompletableFuture<Result<Response>>()
        enqueue(
            object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    result.complete(Result.failure(e))
                }

                override fun onResponse(call: Call, response: Response) {
                    result.complete(Result.success(response))
                }
            },
        )
        return result
    }
}
