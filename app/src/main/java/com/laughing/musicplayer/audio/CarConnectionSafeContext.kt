package com.laughing.musicplayer.audio

import android.content.ContentProvider
import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.PackageManager
import android.content.pm.ProviderInfo
import android.content.res.AssetFileDescriptor
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import androidx.annotation.RequiresApi

/**
 * Guards Media3's [androidx.media3.session.MediaSessionLegacyStub] on Android 13+ (API 33+)
 * devices/emulators that do not have Android Auto (`androidx.car.app.connection` provider)
 * installed.
 *
 * Media3 1.11.1 unconditionally queries `content://androidx.car.app.connection` inside
 * `AndroidAutoConnectionStateObserver` without first checking `PackageManager.resolveContentProvider`,
 * causing `ActivityThread: Failed to find provider info for androidx.car.app.connection` error logs
 * whenever Android Auto is absent. When no provider is present, this wrapper returns
 * `CarConnectionState = 0` (disconnected) in-process and forwards all other URIs and dynamic
 * provider-installed states to the real [ContentResolver].
 */
internal object CarConnectionSafeContext {

    const val CAR_CONNECTION_AUTHORITY = "androidx.car.app.connection"
    const val CAR_CONNECTION_STATE_COLUMN = "CarConnectionState"

    @Suppress("DEPRECATION")
    fun hasCarConnectionProvider(context: Context): Boolean {
        return runCatching {
            context.packageManager.resolveContentProvider(CAR_CONNECTION_AUTHORITY, 0) != null
        }.getOrDefault(false)
    }

    fun wrapIfNeeded(context: Context): Context {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            return context
        }
        if (hasCarConnectionProvider(context)) {
            return context
        }
        return SafeCarConnectionContextWrapper(context)
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private class SafeCarConnectionContextWrapper(
        base: Context
    ) : ContextWrapper(base) {

        private val appCtx: Context = base.applicationContext ?: base
        private val realResolver: ContentResolver = appCtx.contentResolver

        private val safeResolver: ContentResolver? by lazy {
            runCatching {
                ContentResolver.wrap(createSafeProvider(appCtx, realResolver))
            }.getOrNull()
        }

        override fun getApplicationContext(): Context = this

        override fun getContentResolver(): ContentResolver {
            return safeResolver ?: super.getContentResolver()
        }
    }

    internal fun createSafeProvider(
        appCtx: Context,
        realResolver: ContentResolver = appCtx.contentResolver
    ): ContentProvider {
        return ForwardingCarSafeContentProvider(appCtx, realResolver).apply {
            attachInfo(
                appCtx,
                ProviderInfo().apply {
                    authority = "${appCtx.packageName}.car_connection_guard"
                    exported = false
                }
            )
        }
    }

    private class ForwardingCarSafeContentProvider(
        private val appCtx: Context,
        private val realResolver: ContentResolver
    ) : ContentProvider() {

        override fun onCreate(): Boolean = true

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?
        ): Cursor? {
            if (shouldShortCircuitCarQuery(uri)) {
                return disconnectedCursor()
            }
            return realResolver.query(uri, projection, selection, selectionArgs, sortOrder)
        }

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
            cancellationSignal: CancellationSignal?
        ): Cursor? {
            if (shouldShortCircuitCarQuery(uri)) {
                return disconnectedCursor()
            }
            return realResolver.query(
                uri,
                projection,
                selection,
                selectionArgs,
                sortOrder,
                cancellationSignal
            )
        }

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            queryArgs: Bundle?,
            cancellationSignal: CancellationSignal?
        ): Cursor? {
            if (shouldShortCircuitCarQuery(uri)) {
                return disconnectedCursor()
            }
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                realResolver.query(uri, projection, queryArgs, cancellationSignal)
            } else {
                realResolver.query(uri, projection, null, null, null, cancellationSignal)
            }
        }

        override fun getType(uri: Uri): String? {
            return if (uri.authority == CAR_CONNECTION_AUTHORITY && !hasCarConnectionProvider(appCtx)) {
                null
            } else {
                realResolver.getType(uri)
            }
        }

        override fun insert(uri: Uri, values: ContentValues?): Uri? =
            realResolver.insert(uri, values)

        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int =
            realResolver.delete(uri, selection, selectionArgs)

        override fun update(
            uri: Uri,
            values: ContentValues?,
            selection: String?,
            selectionArgs: Array<out String>?
        ): Int = realResolver.update(uri, values, selection, selectionArgs)

        override fun openAssetFile(uri: Uri, mode: String): AssetFileDescriptor? =
            realResolver.openAssetFileDescriptor(uri, mode)

        override fun openAssetFile(
            uri: Uri,
            mode: String,
            signal: CancellationSignal?
        ): AssetFileDescriptor? = realResolver.openAssetFileDescriptor(uri, mode, signal)

        override fun call(method: String, arg: String?, extras: Bundle?): Bundle? = null

        private fun shouldShortCircuitCarQuery(uri: Uri): Boolean {
            return uri.authority == CAR_CONNECTION_AUTHORITY && !hasCarConnectionProvider(appCtx)
        }

        private fun disconnectedCursor(): Cursor {
            return MatrixCursor(arrayOf(CAR_CONNECTION_STATE_COLUMN), 1).apply {
                addRow(arrayOf(0))
            }
        }
    }
}
