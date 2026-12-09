package com.bluegrain.garageaid;

import androidx.annotation.NonNull;
import androidx.room.*;
import java.util.List;

/** Private index. Only ready media may cross the library boundary. */
@Database(entities = {LibraryDatabase.Session.class, LibraryDatabase.Message.class,
        LibraryDatabase.Media.class, LibraryDatabase.Action.class}, version = 1, exportSchema = false)
public abstract class LibraryDatabase extends RoomDatabase {
    public abstract Index index();
    @Entity(tableName = "sessions") public static class Session {
        @PrimaryKey @NonNull public String id = "";
        @NonNull public String title = "";
        public long created;
        public boolean closed;
        public boolean configuration;
        public boolean synced;
    }
    @Entity(tableName = "messages", indices = {@androidx.room.Index("session")}) public static class Message {
        @PrimaryKey @NonNull public String id = "";
        @NonNull public String session = "";
        @NonNull public String role = "";
        @NonNull public String text = "";
        public long created;
        @NonNull public String status = "draft";
        @NonNull public String attachments = "[]";
    }
    @Entity(tableName = "media", indices = {@androidx.room.Index("status")}) public static class Media {
        @PrimaryKey @NonNull public String id = "";
        @NonNull public String type = "photo";
        @NonNull public String label = "";
        public long created;
        @NonNull public String source = "";
        public String session;
        public int width;
        public int height;
        public long durationMs;
        public long mutedFrom = -1;
        @NonNull public String status = "processing";
        @NonNull public String path = "";
        public boolean staged;
        public String stagedSession;
    }
    @Entity(tableName = "actions") public static class Action {
        @PrimaryKey @NonNull public String id = "";
        @NonNull public String result = "";
    }
    @Dao public interface Index {
        @Query("SELECT * FROM sessions ORDER BY created DESC,id") List<Session> sessions();
        @Query("SELECT * FROM sessions WHERE id=:id") Session session(String id);
        @Upsert void save(Session value);
        @Query("DELETE FROM sessions WHERE id=:id") void deleteSession(String id);
        @Query("SELECT * FROM messages WHERE session=:session ORDER BY created,id") List<Message> messages(String session);
        @Query("SELECT * FROM messages WHERE id=:id") Message message(String id);
        @Query("DELETE FROM messages WHERE session=:session") void deleteMessages(String session);
        @Upsert void save(Message value);
        @Query("SELECT * FROM media WHERE status='ready' ORDER BY created DESC,id") List<Media> media();
        @Query("SELECT * FROM media WHERE status!='ready'") List<Media> unfinished();
        @Query("SELECT * FROM media WHERE id=:id AND status='ready'") Media media(String id);
        @Upsert void save(Media value);
        @Query("UPDATE media SET staged=0, stagedSession=NULL WHERE id=:id AND stagedSession=:session")
        void clearStaged(String id, String session);
        @Query("UPDATE media SET label=:label WHERE id=:id AND status='ready'")
        void renameMedia(String id, String label);
        @Query("DELETE FROM media WHERE id=:id") void deleteMedia(String id);
        @Query("SELECT * FROM actions WHERE id=:id") Action action(String id);
        @Insert(onConflict = OnConflictStrategy.IGNORE) void save(Action value);
        @Query("UPDATE actions SET result=:result WHERE id=:id") void updateAction(String id, String result);
        @Query("UPDATE messages SET status='interrupted' WHERE status='sending'") void recoverMessages();
    }
}
