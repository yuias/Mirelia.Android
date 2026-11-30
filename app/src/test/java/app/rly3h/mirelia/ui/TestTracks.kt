package app.rly3h.mirelia.ui

import app.rly3h.mirelia.library.PathKey
import app.rly3h.mirelia.library.db.TrackEntity
import app.rly3h.mirelia.library.db.albumKey
import app.rly3h.mirelia.library.db.artistKey

/** A database row for screen tests. It has no artwork, so Coil is not asked for any. */
fun testTrack(
    path: String,
    title: String,
    artist: String? = null,
    album: String? = null,
    albumArtist: String? = null,
    discNumber: Int? = null,
    trackNumber: Int? = null,
    year: Int? = null,
) = TrackEntity(
    mediaStoreId = 1,
    path = path,
    pathKey = PathKey.of(path),
    sizeBytes = 100,
    mtimeSec = 1,
    title = title,
    artist = artist,
    album = album,
    albumArtist = albumArtist,
    genre = null,
    year = year,
    trackNumber = trackNumber,
    discNumber = discNumber,
    durationMs = 1000,
    sampleRate = 44100,
    channels = 2,
    bitDepth = 16,
    hasArtwork = false,
    legacyEncoding = null,
    albumKey = albumKey(albumArtist, album, path),
    artistKey = artistKey(albumArtist, artist),
)
