package eu.kanade.tachiyomi.ui.reader.model

class InsertPage(val parent: ReaderPage) : ReaderPage(parent.index, parent.url, parent.imageUrl, parent.musicUrl) {

    override var chapter: ReaderChapter = parent.chapter

    init {
        status = State.Ready
        stream = parent.stream
    }
}
