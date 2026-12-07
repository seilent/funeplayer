package net.seilent.funeplayer.engine

import android.os.ParcelFileDescriptor

fun ArtFile.adopt(): ParcelFileDescriptor = ParcelFileDescriptor.adoptFd(fd)

fun ArtFile.close() = adopt().close()
