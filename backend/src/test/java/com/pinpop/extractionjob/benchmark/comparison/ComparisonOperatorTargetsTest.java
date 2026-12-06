package com.pinpop.extractionjob.benchmark.comparison;

import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import tools.jackson.databind.*;
import tools.jackson.databind.node.ObjectNode;
import static org.junit.jupiter.api.Assertions.*;

class ComparisonOperatorTargetsTest {
    private static final ObjectMapper JSON=new ObjectMapper();
    @TempDir Path temporary;

    private JsonNode canonicalPlan(int repetitions,int sources)throws Exception{
        Path root=Path.of("").toAbsolutePath();
        while(root!=null&&!Files.isRegularFile(root.resolve("backend/src/test/resources/async-extraction-capacity/comparison-plan.mjs")))root=root.getParent();
        assertNotNull(root);
        String script="import {livePlan} from "+JSON.writeValueAsString(root.resolve("backend/src/test/resources/async-extraction-capacity/comparison-plan.mjs").toUri().toString())
            +";console.log(JSON.stringify(livePlan("+repetitions+","+sources+")));";
        var process=new ProcessBuilder("node","--input-type=module","-e",script).directory(root.toFile()).redirectError(ProcessBuilder.Redirect.INHERIT).start();
        byte[] output=process.getInputStream().readAllBytes();assertTrue(process.waitFor(10,TimeUnit.SECONDS));assertEquals(0,process.exitValue());
        return JSON.readTree(output);
    }
    @ParameterizedTest @CsvSource({"1,33,99","1,35,105","2,35,210"})
    void preparerAcceptsTheActualCanonicalNodeSchedules(int repetitions,int sources,int offers)throws Exception{
        var plan=canonicalPlan(repetitions,sources);assertEquals(offers,plan.path("jobs").size());
        assertDoesNotThrow(()->ComparisonOperatorTargets.validateLivePlan(plan));
        var snapshot=ComparisonOperatorTargets.captureCommittedInputs(repository(),temporary.resolve("snapshot"));
        Path captured=ComparisonOperatorTargets.captureLivePlan(snapshot,JSON.writeValueAsBytes(plan),temporary.resolve("plan.json"));
        assertEquals(plan,JSON.readTree(Files.readAllBytes(captured)));
    }
    @Test void malformedScheduleCannotBorrowAnAllowedCount()throws Exception{
        var plan=canonicalPlan(1,33);((ObjectNode)plan.path("jobs").get(32)).put("index",34);
        assertThrows(IllegalStateException.class,()->ComparisonOperatorTargets.validateLivePlan(plan));
    }
    private void git(Path root,String... args)throws Exception{
        var command=new ArrayList<>(List.of("/usr/bin/git","-C",root.toString(),"-c","user.name=W5 fixture","-c","user.email=fixture@example.invalid"));command.addAll(List.of(args));
        var process=new ProcessBuilder(command).redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.INHERIT).start();
        assertTrue(process.waitFor(10,TimeUnit.SECONDS));assertEquals(0,process.exitValue());
    }
    private Path repository()throws Exception{
        Path root=Files.createDirectory(temporary.resolve("source"));git(root,"init","-q");
        for(String file:List.of("infra/postgresql/sql/V1__fixture.sql","infra/postgresql/runtime/provision-auth-runtime.sh","infra/postgresql/conf/flyway.conf","infra/postgresql/tests/naver-service-policy-v32-catalog.sql")){
            Path path=root.resolve(file);Files.createDirectories(path.getParent());Files.writeString(path,"committed fixture\n");
        }
        git(root,"add",".");git(root,"commit","-qm","source fixture");return root;
    }
    @Test void dirtyMigrationIsRejectedBeforeCapturingAnyInput()throws Exception{
        Path root=repository(),output=temporary.resolve("snapshot");Files.writeString(root.resolve("infra/postgresql/sql/V1__fixture.sql"),"unreviewed\n");
        assertThrows(IllegalStateException.class,()->ComparisonOperatorTargets.captureCommittedInputs(root,output));assertFalse(Files.exists(output));
    }
    @Test void laterWorktreeMutationCannotChangeTheConsumedSnapshot()throws Exception{
        Path root=repository(),output=temporary.resolve("snapshot");var snapshot=ComparisonOperatorTargets.captureCommittedInputs(root,output);
        Path file=root.resolve("infra/postgresql/sql/V1__fixture.sql");Files.writeString(file,"unreviewed\n");
        assertEquals("committed fixture\n",Files.readString(output.resolve("infra/postgresql/sql/V1__fixture.sql")));
        assertThrows(IllegalStateException.class,snapshot::assertUnchanged);
        git(root,"checkout","--","infra/postgresql/sql/V1__fixture.sql");assertDoesNotThrow(snapshot::assertUnchanged);
        assertEquals(4,snapshot.files().size());
    }
    @Test void committedSymlinksAreNotMaterializedAsMigrationInputs()throws Exception{
        Path root=repository(),file=root.resolve("infra/postgresql/sql/V1__fixture.sql");Files.delete(file);
        Files.createSymbolicLink(file,Path.of("../conf/flyway.conf"));git(root,"add",".");git(root,"commit","-qm","symlink fixture");
        assertThrows(IllegalStateException.class,()->ComparisonOperatorTargets.captureCommittedInputs(root,temporary.resolve("snapshot")));
    }
    @Test void cleanupTriesEveryOwnedContainerAndPreservesFailuresAndRemainingIds(){
        var attempted=new ArrayList<String>();String first="1".repeat(64),second="2".repeat(64);
        var one=new ComparisonOperatorTargets.OwnedHandle(){public String id(){return first;}public void stop(){attempted.add(first);throw new IllegalStateException("fixture stop unavailable");}public boolean absent(String id){return false;}};
        var two=new ComparisonOperatorTargets.OwnedHandle(){public String id(){return second;}public void stop(){attempted.add(second);}public boolean absent(String id){return true;}};
        var result=ComparisonOperatorTargets.cleanupOwned(List.of(one,two));
        assertFalse(result.complete());assertEquals(List.of(second,first),attempted);assertEquals(2,result.failures().size());
        assertEquals(first,result.observations().get(1).get("containerId"));assertEquals(false,result.observations().get(1).get("absent"));
        assertEquals(true,result.observations().getFirst().get("absent"));
    }
    @Test void aSuccessfulStopReturnDoesNotProveTheContainerWasRemoved(){
        var resource=new ComparisonOperatorTargets.OwnedHandle(){public String id(){return "3".repeat(64);}public void stop(){}public boolean absent(String id){return false;}};
        var result=ComparisonOperatorTargets.cleanupOwned(List.of(resource));
        assertFalse(result.complete());assertEquals(1,result.failures().size());assertEquals(false,result.observations().getFirst().get("absent"));
    }
    @Test void removalUsesTheFullIdCapturedBeforeStopClearsTheHandle(){
        String original="4".repeat(64);var current=new java.util.concurrent.atomic.AtomicReference<>(original);
        var resource=new ComparisonOperatorTargets.OwnedHandle(){public String id(){return current.get();}public void stop(){current.set(null);}public boolean absent(String id){assertEquals(original,id);return true;}};
        var result=ComparisonOperatorTargets.cleanupOwned(List.of(resource));
        assertNull(current.get());assertTrue(result.complete());assertEquals(original,result.observations().getFirst().get("containerId"));
    }
}
