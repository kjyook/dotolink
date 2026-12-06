package com.pinpop.extractionjob.benchmark.comparison;

import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.*;
import java.util.concurrent.TimeUnit;
import tools.jackson.databind.ObjectMapper;

/** Two owned target32 clusters; actual adapter carry followed by the unchanged production budget reservation. */
public final class ComparisonQuotaCarryFixture {
    public static void main(String[] args)throws Exception{
        if(args.length!=1)throw new IllegalArgumentException("fixture output required");Path root=Path.of("..").toRealPath();var json=new ObjectMapper();
        Path directory=Files.createTempDirectory("pinpop-w5-quota-",PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------"))).toRealPath();
        try(var owned=new ComparisonOwnedTargets(root,directory)){
            var resources=root.resolve("backend/src/test/resources/async-extraction-capacity");Path plan=directory.resolve("plan.json");
            var generator=new ProcessBuilder("node",resources.resolve("comparison-plan.mjs").toString(),"synthetic-plan",plan.toString()).inheritIO().start();if(!generator.waitFor(10,TimeUnit.SECONDS)||generator.exitValue()!=0)throw new IllegalStateException("fixture plan failed");
            var selected=(tools.jackson.databind.node.ObjectNode)json.readTree(Files.readAllBytes(plan));var arms=json.createArrayNode().add(selected.path("arms").get(0)).add(selected.path("arms").get(1));var jobs=json.createArrayNode();for(var row:selected.path("jobs"))if(row.path("armId").equals(arms.get(0).path("id"))||row.path("armId").equals(arms.get(1).path("id")))jobs.add(row);selected.set("arms",arms);selected.set("jobs",jobs);Files.write(plan,json.writeValueAsBytes(selected));
            var targets=owned.create(selected,plan);var input=directory.resolve("input.json");ComparisonOwnedTargets.write(input,Map.of("targets",targets,"output",Path.of(args[0]).toAbsolutePath().toString()));
            var run=new ProcessBuilder("node",resources.resolve("comparison-loader.mjs").toString(),"quota-fixture",input.toString()).inheritIO().start();if(!run.waitFor(30,TimeUnit.SECONDS)){run.destroyForcibly();throw new IllegalStateException("fixture quota carry timed out");}if(run.exitValue()!=0)throw new IllegalStateException("fixture quota carry failed");
            owned.verifyFiveReservationsOnly();
            var output=Path.of(args[0]);var result=(tools.jackson.databind.node.ObjectNode)json.readTree(Files.readAllBytes(output));result.set("sourceReadiness",json.valueToTree(owned.sourceReadinessEvidence()));result.put("productionReservationsAccepted",5);result.put("sixthRejected",true);Files.write(output,json.writeValueAsBytes(result));
            System.out.println("W5 actual quota carry and production 5-accepted/6th-denied passed; provider calls=0.");
        }finally{try(var paths=Files.walk(directory)){for(var path:paths.sorted(Comparator.reverseOrder()).toList())Files.deleteIfExists(path);}}
    }
}
