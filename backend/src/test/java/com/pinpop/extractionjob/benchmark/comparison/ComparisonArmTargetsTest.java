package com.pinpop.extractionjob.benchmark.comparison;

import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.ObjectMapper;
import static org.assertj.core.api.Assertions.*;

class ComparisonArmTargetsTest {
    @TempDir Path directory;
    @Test void inventoryMustRemainPrivateBoundedAndHashBound()throws Exception{
        var json=new ObjectMapper();directory=directory.toRealPath();Files.setPosixFilePermissions(directory,PosixFilePermissions.fromString("rwx------"));
        Path path=directory.resolve("arms.json");byte[] raw="[{\"id\":\"one\"}]".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        Files.write(path,raw);Files.setPosixFilePermissions(path,PosixFilePermissions.fromString("rw-------"));
        var descriptor=json.valueToTree(Map.of("path",path.toString(),"sha256",ComparisonRuntime.sha(raw),"count",1));
        assertThat(ComparisonRuntimeSettings.armTargets(descriptor).size()).isEqualTo(1);
        var changed=descriptor.deepCopy();((tools.jackson.databind.node.ObjectNode)changed).put("count",2);
        assertThatThrownBy(()->ComparisonRuntimeSettings.armTargets(changed)).isInstanceOf(java.io.IOException.class);
        Files.setPosixFilePermissions(path,PosixFilePermissions.fromString("rw-r--r--"));
        assertThatThrownBy(()->ComparisonRuntimeSettings.armTargets(descriptor)).isInstanceOf(java.io.IOException.class);
        Files.setPosixFilePermissions(path,PosixFilePermissions.fromString("rw-------"));
        Path link=directory.resolve("hardlink");Files.createLink(link,path);
        assertThatThrownBy(()->ComparisonRuntimeSettings.armTargets(descriptor)).isInstanceOf(java.io.IOException.class);Files.delete(link);
        Files.writeString(path,"[]");assertThatThrownBy(()->ComparisonRuntimeSettings.armTargets(descriptor)).isInstanceOf(java.io.IOException.class);
        Files.delete(path);Files.createSymbolicLink(path,link);
        assertThatThrownBy(()->ComparisonRuntimeSettings.armTargets(descriptor)).isInstanceOf(java.io.IOException.class);
    }
}
