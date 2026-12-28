package es.retolab;

import java.util.UUID;

@FunctionalInterface
interface WorkspaceResetHook {
    void onWorkspaceReplaced(UUID previousGeneration);
}
