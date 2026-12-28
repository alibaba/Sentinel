/*
 * Copyright 1999-2018 Alibaba Group Holding Ltd.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.alibaba.csp.sentinel.datasource;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.attribute.FileTime;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.FutureTask;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import com.alibaba.csp.sentinel.property.PropertyListener;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.fail;

public class FileRefreshableDataSourceTest {

    @Rule
    public TemporaryFolder temporaryFolder = new TemporaryFolder();

    @Test
    public void testInvalidFileDoesNotStartRefreshThread() throws Exception {
        File directory = temporaryFolder.newFolder();
        ThreadGroup group = new ThreadGroup("file-refresh-validation-test");
        FutureTask<Integer> construction = new FutureTask<>(() -> {
            try {
                FileRefreshableDataSource<String> dataSource = new FileRefreshableDataSource<>(directory,
                    source -> source, TimeUnit.DAYS.toMillis(1), 1024, StandardCharsets.UTF_8);
                dataSource.close();
                fail("Expected an IllegalArgumentException for a directory");
            } catch (IllegalArgumentException expected) {
                assertEquals("File can't be null or a directory", expected.getMessage());
            }

            // The refresh thread inherits this group from the constructor thread.
            return group.enumerate(new Thread[2], false);
        });
        Thread constructor = new Thread(group, construction, "file-data-source-constructor");
        constructor.setDaemon(true);
        constructor.start();

        assertEquals("Only the constructor thread should be present", 1,
            construction.get(10, TimeUnit.SECONDS).intValue());
    }

    @Test
    public void testLoadsFileAndRefreshesProperty() throws Exception {
        File file = temporaryFolder.newFile();
        Files.write(file.toPath(), "initial".getBytes(StandardCharsets.UTF_8));
        long initialLastModified = file.lastModified();
        FileRefreshableDataSource<String> dataSource = new FileRefreshableDataSource<>(file, source -> source,
            10, 1024, StandardCharsets.UTF_8);
        try {
            BlockingQueue<String> values = new LinkedBlockingQueue<>();
            dataSource.getProperty().addListener(new PropertyListener<String>() {
                @Override
                public void configLoad(String value) {
                    values.add(value);
                }

                @Override
                public void configUpdate(String value) {
                    values.add(value);
                }
            });
            assertEquals("initial", values.poll());

            Files.write(file.toPath(), "updated".getBytes(StandardCharsets.UTF_8));
            Files.setLastModifiedTime(file.toPath(), FileTime.fromMillis(initialLastModified - 60_000));
            assertEquals("updated", values.poll(10, TimeUnit.SECONDS));
        } finally {
            dataSource.close();
        }
    }
}
