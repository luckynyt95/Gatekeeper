package android.content;
import java.util.Map;
/** Minimal stub of the Android interface, only what Prefs uses. */
public interface SharedPreferences {
    boolean getBoolean(String k, boolean def);
    int getInt(String k, int def);
    long getLong(String k, long def);
    String getString(String k, String def);
    Map<String, ?> getAll();
    Editor edit();
    interface Editor {
        Editor putBoolean(String k, boolean v);
        Editor putInt(String k, int v);
        Editor putLong(String k, long v);
        Editor putString(String k, String v);
        Editor remove(String k);
        boolean commit();
        void apply();
    }
}
