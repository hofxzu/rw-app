# AndroidViewModel is constructed reflectively by Lifecycle.
-keepclassmembers class dev.rw.console.PanelModel {
    public <init>(android.app.Application);
}
