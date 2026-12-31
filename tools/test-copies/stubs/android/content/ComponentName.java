package android.content;

public class ComponentName {
    private final String pkg;
    private final String cls;

    public ComponentName(Context c, Class<?> cls) {
        this.pkg = c.getPackageName();
        this.cls = cls.getName();
    }

    public String getPackageName() { return pkg; }
    public String getClassName() { return cls; }
}
