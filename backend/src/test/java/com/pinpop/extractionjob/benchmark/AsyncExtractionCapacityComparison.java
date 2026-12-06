package com.pinpop.extractionjob.benchmark;

import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.*;
import java.util.concurrent.TimeUnit;
import com.pinpop.extractionjob.benchmark.comparison.ComparisonOwnedTargets;
import tools.jackson.databind.ObjectMapper;

/** Explicit opt-in synthetic campaign. Never reads .env or connects to configured application services. */
public final class AsyncExtractionCapacityComparison {
    public static void main(String[] args)throws Exception {
        if(args.length!=2)throw new IllegalArgumentException("synthetic output required; no standalone paid mode");
        if(args[0].equals("faults")){com.pinpop.extractionjob.benchmark.comparison.ComparisonFaultCampaigns.runAll(Path.of(args[1]));return;}
        run(args[0],Path.of(args[1]));
    }
    public static void run(String mode,Path requestedOutput)throws Exception {
        var fault=mode.startsWith("fault-")?com.pinpop.extractionjob.benchmark.comparison.ComparisonFaultScripts.parse(mode.substring(6)):com.pinpop.extractionjob.benchmark.comparison.ComparisonFaultScripts.Case.NORMAL;
        if(!Set.of("synthetic","smoke","transition-smoke").contains(mode)&&fault==com.pinpop.extractionjob.benchmark.comparison.ComparisonFaultScripts.Case.NORMAL)throw new IllegalArgumentException("unknown fixture mode");
        Path root=Path.of("..").toRealPath(),output=requestedOutput.toAbsolutePath();Files.createDirectories(output.getParent());
        if(Files.exists(output))throw new IllegalArgumentException("report already exists; choose a new output path");
        // Keep the fourteen-arm BIND below the unchanged 16-KiB pipe limit.
        // macOS java.io.tmpdir repeats a long per-user prefix in every session path.
        Path directory=Files.createTempDirectory(Path.of("/tmp").toRealPath(),"w5-",PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------"))).toRealPath();
        try(var targets=new ComparisonOwnedTargets(root,directory)){
            Path plan=directory.resolve("plan.json");var resources=root.resolve("backend/src/test/resources/async-extraction-capacity");
            var command=new ArrayList<String>(List.of("node",resources.resolve("comparison-plan.mjs").toString()));
            if(fault==com.pinpop.extractionjob.benchmark.comparison.ComparisonFaultScripts.Case.NORMAL)command.add("synthetic-plan");else{command.add("fault-plan");command.add(fault.name());}
            command.add(plan.toString());var generate=new ProcessBuilder(command).inheritIO().start();
            if(!generate.waitFor(10,TimeUnit.SECONDS)||generate.exitValue()!=0)throw new IllegalStateException("synthetic plan generation failed");
            var json=new ObjectMapper();var measurement=json.readTree(Files.readAllBytes(plan));
            if(mode.equals("smoke")||mode.equals("transition-smoke")){
                int count=mode.equals("smoke")?1:2;var object=(tools.jackson.databind.node.ObjectNode)measurement;
                var arms=json.createArrayNode();var ids=new HashSet<String>();for(int i=0;i<count;i++){var arm=measurement.path("arms").get(i);arms.add(arm);ids.add(arm.path("id").asText());}
                var jobs=json.createArrayNode();for(var row:measurement.path("jobs"))if(ids.contains(row.path("armId").asText()))jobs.add(row);
                object.set("arms",arms);object.set("jobs",jobs);Files.write(plan,json.writeValueAsBytes(object));
            }
            var bindings=targets.create(measurement,plan,fault);
            Path input=directory.resolve("input.json");ComparisonOwnedTargets.write(input,Map.of("mode","synthetic-loopback-only","faultCase",fault.name(),"sourceRoot",root.toString(),"targets",bindings,
                "java",Path.of(System.getProperty("java.home"),"bin/java").toRealPath().toString(),"bundle",Path.of("build/async-extraction-comparison/bundle").toRealPath().toString(),
                "fixtureJar",Path.of("build/async-extraction-comparison/fixture/comparison-fixture.jar").toRealPath().toString(),"output",output.toString()));
            var process=new ProcessBuilder("node",resources.resolve("comparison-loader.mjs").toString(),"synthetic",input.toString()).inheritIO().start();
            if(!process.waitFor(3700,TimeUnit.SECONDS)){process.destroy();if(!process.waitFor(130,TimeUnit.SECONDS))process.destroyForcibly();throw new IllegalStateException("synthetic campaign watchdog elapsed");}
            if(process.exitValue()!=0)throw new IllegalStateException("synthetic campaign failed; sanitized report retained");
            System.out.println("W5 owned target32/two-JVM synthetic campaign completed; live provider calls=0.");
        }finally{
            try(var paths=Files.walk(directory)){for(var path:paths.sorted(Comparator.reverseOrder()).toList())Files.deleteIfExists(path);}
        }
    }
    private AsyncExtractionCapacityComparison(){}
}
