package com.pinpop.extractionjob.benchmark.comparison;

import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.*;
import com.pinpop.extractionjob.benchmark.AsyncExtractionCapacityComparison;
import tools.jackson.databind.ObjectMapper;

/** Explicit finite fault suite, separate from the normal two-repeat matrix. */
public final class ComparisonFaultCampaigns {
    public static void runAll(Path output)throws Exception {
        output=output.toAbsolutePath();Files.createDirectories(output.getParent());
        if(Files.exists(output))throw new IllegalArgumentException("fault report already exists");
        Path cases=Files.createDirectory(output.resolveSibling(output.getFileName()+"-cases"),PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
        var json=new ObjectMapper();var results=new ArrayList<Object>();
        for(var fault:ComparisonFaultScripts.campaigns()){
            Path report=cases.resolve(fault.name()+".json");
            AsyncExtractionCapacityComparison.run("fault-"+fault.name(),report);
            var evidence=json.readTree(Files.readAllBytes(report));
            if(!evidence.path("fixtureExpectationSatisfied").asBoolean())throw new IllegalStateException("fault expectation failed; original receipt retained");
            results.add(Map.of("case",fault.name(),"report",report.toString(),"status",evidence.path("status").asText(),"unknown",evidence.path("unknown").asBoolean(),"fixtureExpectationSatisfied",true));
        }
        ComparisonOwnedTargets.write(output,Map.of("version",3,"kind","synthetic-faults-only","cases",results,"liveProviderCalls",0,"realCredentialReads",0));
    }
    private ComparisonFaultCampaigns(){}
}
