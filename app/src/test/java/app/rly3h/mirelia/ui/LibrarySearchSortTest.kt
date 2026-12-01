package app.rly3h.mirelia.ui

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.rly3h.mirelia.library.AlbumSortField
import app.rly3h.mirelia.library.ArtistSortField
import app.rly3h.mirelia.library.LibraryRepository
import app.rly3h.mirelia.library.SongSortField
import app.rly3h.mirelia.library.SortOrder
import app.rly3h.mirelia.library.db.MireliaDatabase
import app.rly3h.mirelia.ui.albums.AlbumsViewModel
import app.rly3h.mirelia.ui.artists.ArtistsViewModel
import app.rly3h.mirelia.ui.songs.SongsViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The filtering, sorting and track collection behind the Songs, Albums and Artists tabs. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class LibrarySearchSortTest {
    private lateinit var db: MireliaDatabase
    private lateinit var repository: LibraryRepository

    @Before
    fun setUp() {
        // viewModelScope runs on Main, which the blocking waits below would otherwise hold up.
        Dispatchers.setMain(UnconfinedTestDispatcher())
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), MireliaDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repository = LibraryRepository(db.trackDao())
        runBlocking {
            db.trackDao().upsertAll(
                listOf(
                    testTrack("/m/zeta2.flac", "Zeta Two", "The Band", "Zeta", trackNumber = 2, year = 2005),
                    testTrack("/m/zeta1.flac", "Zeta One", "The Band", "Zeta", trackNumber = 1, year = 2005),
                    testTrack("/m/mid1.flac", "ハロー World", "Band", "Mid", trackNumber = 1, year = 1999),
                    testTrack("/m/alpha1.flac", "Alpha One", "Cat", "Alpha", trackNumber = 1),
                ),
            )
        }
    }

    @After
    fun tearDown() {
        db.close()
        Dispatchers.resetMain()
    }

    private fun <T> Flow<T>.await(condition: (T) -> Boolean): T = runBlocking { withTimeout(10_000) { first(condition) } }

    @Test
    fun songsMatchAcrossWidthKanaAndFields() {
        val viewModel = SongsViewModel(repository) {}
        viewModel.state.await { it.songs != null }

        viewModel.setQuery("ﾊﾛ")
        viewModel.state.await { state -> state.songs?.map { it.title } == listOf("ハロー World") }
        // Every term has to match, each in any field: "band" is in the artist, "zeta" in the title.
        viewModel.setQuery("the band  zeta")
        viewModel.state.await { state -> state.songs?.map { it.title } == listOf("Zeta One", "Zeta Two") }
        viewModel.setQuery("")
        viewModel.state.await { it.songs?.size == 4 }
    }

    @Test
    fun songsByYearDescendingKeepTitleOrderAndUnknownLast() {
        val viewModel = SongsViewModel(repository, flowOf(SortOrder(SongSortField.YEAR, descending = true))) {}

        val titles = viewModel.state.await { it.songs != null }.songs!!.map { it.title }

        assertEquals(listOf("Zeta One", "Zeta Two", "ハロー World", "Alpha One"), titles)
    }

    @Test
    fun albumsByArtistIgnoreTheLeadingArticle() {
        val viewModel = AlbumsViewModel(repository, flowOf(SortOrder(AlbumSortField.ARTIST)))

        val albums = viewModel.state.await { it.albums != null }.albums!!

        // "Band" and "The Band" share a key, so their albums stay in title order.
        assertEquals(listOf("Mid", "Zeta", "Alpha"), albums.map { it.title })
        assertEquals(listOf(1999, 2005, null), albums.map { it.year })
    }

    @Test
    fun listedAlbumsPlayInListOrderEachInTrackOrder() {
        val viewModel = AlbumsViewModel(repository, flowOf(SortOrder(AlbumSortField.TITLE, descending = true)))
        viewModel.setQuery("band")
        viewModel.state.await { state -> state.albums?.map { it.title } == listOf("Zeta", "Mid") }

        val paths = runBlocking { viewModel.listedPaths() }

        assertEquals(listOf("/m/zeta1.flac", "/m/zeta2.flac", "/m/mid1.flac"), paths)
    }

    @Test
    fun listedArtistsPlayInListOrder() {
        val viewModel = ArtistsViewModel(repository, flowOf(SortOrder(ArtistSortField.NAME, descending = true)))
        // "Band" and "The Band" share a sort key, so they keep the database's order.
        viewModel.state.await { state -> state.artists?.map { it.name } == listOf("Cat", "Band", "The Band") }
        viewModel.setQuery("ba")
        viewModel.state.await { state -> state.artists?.map { it.name } == listOf("Band", "The Band") }

        val paths = runBlocking { viewModel.listedPaths() }

        assertEquals(listOf("/m/mid1.flac", "/m/zeta1.flac", "/m/zeta2.flac"), paths)
    }
}
