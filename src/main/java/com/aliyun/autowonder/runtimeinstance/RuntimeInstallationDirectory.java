package com.aliyun.autowonder.runtimeinstance;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Objects;

/** Directory hints are observations bound to the current installation, never installation authority. */
final class RuntimeInstallationDirectory {
    private static final ObjectMapper JSON=new ObjectMapper();
    private RuntimeInstallationDirectory() {}
    static String reported(RuntimeInstanceDO row) {
        try {
            var summary=JSON.readTree(Objects.toString(row.getResourceSummary(),"{}"));
            if(summary==null) return null;
            var report=summary.path("installation");
            String path=report.path("directory").asText("");
            if(!Objects.equals(report.path("installationId").asText(),row.getInstallationId())
                    || !Long.toString(row.getId()).equals(report.path("runtimeInstanceId").asText())
                    || path.length()>4096 || !path.startsWith("/") || path.equals("/")
                    || path.codePoints().anyMatch(Character::isISOControl)) return null;
            var nativePath=java.nio.file.Path.of(path);
            return nativePath.isAbsolute() && nativePath.normalize().toString().equals(path)?path:null;
        } catch(java.io.IOException|java.nio.file.InvalidPathException invalid) {return null;}
    }
    static String reportedOs(RuntimeInstanceDO row) {
        String os=row.getTargetOs();
        try {
            if(os==null || os.isBlank()) {
                var summary=JSON.readTree(Objects.toString(row.getResourceSummary(),"{}"));
                if(summary!=null) os=summary.path("machine").path("os").asText(summary.path("bootstrapOs").asText(""));
            }
            if(os==null || os.isBlank()) {
                var manifest=JSON.readTree(Objects.toString(row.getBootstrapManifest(),"{}"));
                if(manifest!=null) os=manifest.path("os").asText("");
            }
        } catch(java.io.IOException invalid) {return null;}
        return switch(Objects.toString(os,"")) {case "macos","darwin"->"darwin";case "linux","windows"->os;default->null;};
    }

    // Keep the default short: the per-installation Unix socket paths also include
    // the user's home, the state directory and the worker/proxy generation.
    static String defaultAssignment(long id) {
        return "AUTOWONDER_MANAGED_ROOT=\"${AUTOWONDER_MANAGED_ROOT:-$HOME/.aw-r"+id+"}\"";
    }

    // Run in a subshell so a copied reconnect/reinstall never redirects the next
    // launch in this terminal. The old current.json is only a routing hint. The
    // native launcher still verifies platform, runtime and installation identity.
    static String inOriginalDirectory(long id,String reported,String command) {
        String selection;
        if(reported!=null) {
            selection="export AUTOWONDER_MANAGED_ROOT="+RuntimeBootstrapService.sh(reported);
        } else {
            String legacy="\"$HOME/.autowonder/managed/current.json\"";
            selection="if [ -z \"${AUTOWONDER_MANAGED_ROOT:-}\" ] && [ ! -e \"$HOME/.aw-r"+id+"/current.json\" ]"
                    +" && [ -f "+legacy+" ] && grep -Eq '\"runtimeInstanceId\"[[:space:]]*:[[:space:]]*\""+id+"\"' "+legacy
                    +"; then export AUTOWONDER_MANAGED_ROOT=\"$HOME/.autowonder/managed\"; else export "+defaultAssignment(id)+"; fi";
        }
        return "("+selection+"; "+command+")";
    }
}
