package intrinsic;

import net.fabricmc.loader.api.entrypoint.PreLaunchEntrypoint;

public final class IntrinsicPreLaunch implements PreLaunchEntrypoint {
    
    @Override
    public void onPreLaunch() {
        Intrinsic.initialize();
    }
}
