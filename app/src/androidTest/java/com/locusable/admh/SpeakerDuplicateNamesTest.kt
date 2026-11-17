package com.locusable.admh

import android.database.sqlite.SQLiteDatabase
import com.locusable.admh.speaker.allowDuplicateSpeakerNames
import org.junit.Assert.*
import org.junit.Test

class SpeakerDuplicateNamesTest {
    @Test fun migrationPreservesProfilesLinksAndAllowsDuplicateNames() {
        SQLiteDatabase.create(null).use { db ->
            db.setForeignKeyConstraintsEnabled(true)
            db.execSQL("CREATE TABLE speaker_profile(id TEXT PRIMARY KEY NOT NULL,name TEXT NOT NULL UNIQUE,embedding TEXT NOT NULL,model_version TEXT NOT NULL,is_self INTEGER NOT NULL DEFAULT 0,created_at INTEGER NOT NULL)")
            db.execSQL("CREATE UNIQUE INDEX speaker_self ON speaker_profile(is_self) WHERE is_self=1")
            db.execSQL("CREATE TABLE ambient_memory(id TEXT PRIMARY KEY,speaker_id TEXT REFERENCES speaker_profile(id) ON DELETE SET NULL)")
            db.execSQL("INSERT INTO speaker_profile VALUES('a','同名','encrypted-a','v1',1,123),('b','原名','encrypted-b','v1',0,456)")
            db.execSQL("INSERT INTO ambient_memory VALUES('m1','a'),('m2','b'),('m3',NULL)")
            db.beginTransaction()
            try { db.allowDuplicateSpeakerNames(); db.setTransactionSuccessful() } finally { db.endTransaction() }
            db.execSQL("UPDATE speaker_profile SET name='同名' WHERE id='b'")
            db.execSQL("INSERT INTO speaker_profile VALUES('c','同名','encrypted-c','v1',0,789)")
            db.rawQuery("SELECT COUNT(*) FROM speaker_profile WHERE name='同名'",null).use { it.moveToFirst(); assertEquals(3,it.getInt(0)) }
            db.rawQuery("SELECT speaker_id FROM ambient_memory ORDER BY id",null).use {
                assertTrue(it.moveToNext()); assertEquals("a",it.getString(0))
                assertTrue(it.moveToNext()); assertEquals("b",it.getString(0))
                assertTrue(it.moveToNext()); assertTrue(it.isNull(0))
            }
            db.rawQuery("SELECT embedding,is_self,created_at FROM speaker_profile WHERE id='a'",null).use {
                it.moveToFirst(); assertEquals("encrypted-a",it.getString(0)); assertEquals(1,it.getInt(1)); assertEquals(123L,it.getLong(2))
            }
            db.execSQL("DELETE FROM speaker_profile WHERE id='b'")
            db.rawQuery("SELECT speaker_id FROM ambient_memory WHERE id='m2'",null).use { it.moveToFirst(); assertTrue(it.isNull(0)) }
            db.rawQuery("PRAGMA foreign_key_check",null).use { assertFalse(it.moveToFirst()) }
        }
    }
}
