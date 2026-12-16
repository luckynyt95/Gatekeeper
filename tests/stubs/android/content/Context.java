package android.content;
import java.util.HashMap;
import java.util.Map;
/** Stub Context backed by one in-memory map = the "disk".
 *  A new Context over the same map simulates process restart. */
public class Context {
    public static final int MODE_PRIVATE = 0;
    private final Map<String, Object> disk;
    public Context(Map<String, Object> disk) { this.disk = disk; }
    public SharedPreferences getSharedPreferences(String name, int mode) {
        return new SharedPreferences() {
            public boolean getBoolean(String k, boolean d) {
                Object v = disk.get(k); return v == null ? d : (Boolean) v; }
            public int getInt(String k, int d) {
                Object v = disk.get(k); return v == null ? d : (Integer) v; }
            public long getLong(String k, long d) {
                Object v = disk.get(k); return v == null ? d : (Long) v; }
            public String getString(String k, String d) {
                Object v = disk.get(k); return v == null ? d : (String) v; }
            public Map<String, ?> getAll() { return new HashMap<>(disk); }
            public Editor edit() {
                final Map<String, Object> pending = new HashMap<>();
                final java.util.Set<String> removals = new java.util.HashSet<>();
                return new Editor() {
                    public Editor putBoolean(String k, boolean v) { pending.put(k, v); return this; }
                    public Editor putInt(String k, int v) { pending.put(k, v); return this; }
                    public Editor putLong(String k, long v) { pending.put(k, v); return this; }
                    public Editor putString(String k, String v) { pending.put(k, v); return this; }
                    public Editor remove(String k) { removals.add(k); return this; }
                    public boolean commit() { flush(); return true; }
                    public void apply() { flush(); }
                    private void flush() {
                        for (String k : removals) disk.remove(k);
                        disk.putAll(pending);
                    }
                };
            }
        };
    }
}
