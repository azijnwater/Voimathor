# The Retroid Pocket Duo test build. Nothing from the root helpers is kept, so what the two activities can't reach is
# not in the APK.
-keepattributes SourceFile,LineNumberTable

# The panel can also draw setup's companion, which leads to setup, the panel service and the root clients. This build
# has no setup.
-assumevalues class fi.voima.thor.panel.ui.SetupCompanionState {
    boolean getActive() return false;
}
