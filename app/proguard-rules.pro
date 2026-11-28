# LSPosed instantiates the class named in META-INF/xposed/java_init.list.
-keep,allowoptimization class com.wellorbetter.longscreenshot.ScrollScreenshotModule {
    public <init>();
}
