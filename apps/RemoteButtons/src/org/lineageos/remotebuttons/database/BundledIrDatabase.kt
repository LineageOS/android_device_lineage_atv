/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.remotebuttons.database

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.lineageos.remotebuttons.ir.CodeSet
import org.lineageos.remotebuttons.ir.DeviceType
import org.lineageos.remotebuttons.ir.IrCode
import org.lineageos.remotebuttons.ir.IrKey

/**
 * IR code sets from an SQLite database bundled as an app asset, with the layout of the stock Xiaomi
 * database: `brand(id, name, initial)`, `type_brand_rank(type, brand, rank)`, `brand_code_set(type,
 * brand, code_set, rank)` and `code_set(id, descriptor, power, vol_up, vol_down)`, plus optional
 * columns for other [IrKey]s, named by their ids. Types are 2 for TVs and 7 for soundbars and
 * receivers.
 *
 * Keys become [IrCode.Raw] codes of [Spec.format], and a code set's descriptor its
 * [CodeSet.rawParameters].
 */
class BundledIrDatabase private constructor(context: Context, private val spec: Spec) :
    SQLiteOpenHelper(context, spec.asset, null, spec.version), IrDatabase {

    /**
     * @param asset File name of the asset, also used for the app's copy of it.
     * @param version PRAGMA user_version of the asset; bump both when the asset changes.
     * @param format [IrCode.Raw.format] of the keys.
     * @param idPrefix Prefix of the [CodeSet.id]s, followed by the code set's row id.
     */
    data class Spec(val asset: String, val version: Int, val format: String, val idPrefix: String)

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE brand (id INTEGER PRIMARY KEY, name TEXT NOT NULL, initial TEXT NOT NULL)"
        )
        db.execSQL("CREATE TABLE type_brand_rank (type INTEGER, brand INTEGER, rank INTEGER)")
        db.execSQL(
            "CREATE TABLE brand_code_set (type INTEGER, brand INTEGER, code_set INTEGER, rank INTEGER)"
        )
        db.execSQL(
            "CREATE TABLE code_set (id INTEGER PRIMARY KEY, descriptor TEXT, " +
                "power TEXT, vol_up TEXT, vol_down TEXT, input TEXT)"
        )
        db.execSQL("CREATE INDEX brand_code_set_idx ON brand_code_set (type, brand, rank)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

    override suspend fun brands(type: DeviceType) =
        queryBrands(
            "SELECT DISTINCT b.id, b.name FROM brand b JOIN brand_code_set r ON r.brand = b.id " +
                "WHERE r.type = ? ORDER BY b.initial, b.name COLLATE NOCASE",
            type.dbId.toString(),
        )

    override suspend fun popularBrands(type: DeviceType) =
        queryBrands(
            "SELECT b.id, b.name FROM type_brand_rank p JOIN brand b ON b.id = p.brand " +
                "WHERE p.type = ? AND EXISTS (SELECT 1 FROM brand_code_set r WHERE r.type = p.type AND r.brand = p.brand) " +
                "ORDER BY p.rank LIMIT $POPULAR_BRANDS",
            type.dbId.toString(),
        )

    override suspend fun codeSets(type: DeviceType, brand: Brand) =
        withContext(Dispatchers.IO) {
            readableDatabase
                .rawQuery(
                    "SELECT s.* FROM brand_code_set r " +
                        "JOIN code_set s ON s.id = r.code_set WHERE r.type = ? AND r.brand = ? ORDER BY r.rank",
                    arrayOf(type.dbId.toString(), brand.id),
                )
                .use { c ->
                    val id = c.getColumnIndexOrThrow("id")
                    val descriptor = c.getColumnIndexOrThrow("descriptor")
                    // Databases may lack the columns of some keys
                    val columns =
                        IrKey.entries.mapNotNull { key ->
                            c.getColumnIndex(key.id).takeIf { it >= 0 }?.let { key to it }
                        }
                    buildList {
                        while (c.moveToNext()) {
                            val keys =
                                columns
                                    .mapNotNull { (key, column) ->
                                        c.getString(column)?.let {
                                            key to IrCode.Raw(spec.format, it)
                                        }
                                    }
                                    .toMap()
                            add(
                                CodeSet(
                                    "${spec.idPrefix}/${c.getInt(id)}",
                                    keys,
                                    rawParameters = c.getString(descriptor),
                                )
                            )
                        }
                    }
                }
        }

    private suspend fun queryBrands(sql: String, vararg args: String) =
        withContext(Dispatchers.IO) {
            readableDatabase.rawQuery(sql, args).use { c ->
                buildList {
                    while (c.moveToNext()) add(Brand(c.getInt(0).toString(), c.getString(1)))
                }
            }
        }

    companion object {
        private const val POPULAR_BRANDS = 10

        private val instances = mutableMapOf<Spec, BundledIrDatabase>()

        /** Device type ids in the database; soundbars and receivers share "PA" codes. */
        private val DeviceType.dbId
            get() =
                when (this) {
                    DeviceType.TV -> 2
                    DeviceType.SOUNDBAR,
                    DeviceType.RECEIVER -> 7
                }

        /** One helper per asset and process, shared by the wizard and TV Settings. */
        fun get(context: Context, spec: Spec): BundledIrDatabase =
            synchronized(instances) {
                instances.getOrPut(spec) {
                    val appContext = context.applicationContext
                    installBundledDatabase(appContext, spec)
                    BundledIrDatabase(appContext, spec)
                }
            }

        /** Seeds the app database from its asset on first use, or repairs an empty old database. */
        private fun installBundledDatabase(context: Context, spec: Spec) {
            val databaseFile = context.getDatabasePath(spec.asset)
            // Copied again when missing, empty, or older than the bundled asset.
            val installedVersion =
                if (!databaseFile.exists()) 0
                else
                    runCatching {
                            SQLiteDatabase.openDatabase(
                                    databaseFile.absolutePath,
                                    null,
                                    SQLiteDatabase.OPEN_READONLY,
                                )
                                .use { db ->
                                    val populated =
                                        db.rawQuery("SELECT 1 FROM code_set LIMIT 1", null).use {
                                            it.moveToFirst()
                                        }
                                    if (populated) db.version else 0
                                }
                        }
                        .getOrDefault(0)
            if (installedVersion >= spec.version) return

            databaseFile.parentFile?.mkdirs()
            val temporaryFile = File(databaseFile.parentFile, "${spec.asset}.tmp")
            temporaryFile.delete()
            context.assets.open(spec.asset).use { input ->
                temporaryFile.outputStream().use { output -> input.copyTo(output) }
            }
            // Replace an empty database left by an earlier app version.
            databaseFile.delete()
            File("${databaseFile.path}-wal").delete()
            File("${databaseFile.path}-shm").delete()
            check(temporaryFile.renameTo(databaseFile)) { "Could not install bundled IR database" }
        }
    }
}
