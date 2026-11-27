/*
MIT License

Copyright (c) 2026 Viru Gajanayake

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.
 */


package com.github.vgaj.phd.server.monitor.sni;

import com.github.vgaj.phd.common.util.EpochMinuteUtil;
import com.github.vgaj.phd.server.address.SourceAndDestinationAddress;
import com.github.vgaj.phd.server.address.SourceAndDestinationAddressFactory;
import com.github.vgaj.phd.server.lookup.DestinationSniLookup;
import com.github.vgaj.phd.server.messages.MessageInterface;
import com.github.vgaj.phd.server.messages.Messages;
import com.github.vgaj.phd.server.store.SniDataStore;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Launches tshark to capture TLS ClientHello messages on the monitored NICs and records the
 * Server Name Indication (SNI) for each source/destination address pair.
 * If tshark exits unexpectedly it is restarted.
 */
@Component
public class TsharkSniMonitor implements Runnable {
    private final MessageInterface messages = Messages.getLogger(this.getClass());

    @Autowired
    private DestinationSniLookup destinationSniLookup;

    @Autowired
    private SniDataStore sniDataStore;

    @Autowired
    private SourceAndDestinationAddressFactory addressFactory;

    @Value("${phd.sni.enabled:true}")
    private boolean enabled;

    @Value("${phd.sni.interfaces:}")
    private String interfaces;

    @Value("${phd.sni.tshark.path:/usr/bin/tshark}")
    private String tsharkPath;

    @Value("${phd.sni.capture.filter}")
    private String captureFilter;

    @Value("${phd.sni.session.reset.packets:100000}")
    private int sessionResetPackets;

    @Value("${phd.sni.restart.delay.seconds:30}")
    private int restartDelaySeconds;

    private Thread monitorThread;
    private volatile Process process;
    private volatile boolean isShuttingDown = false;

    // Guards starting tshark against shutdown so that a process can't be started after stop() has run
    private final Object processLock = new Object();

    // Occurs after @PostConstruct
    @EventListener(ApplicationReadyEvent.class)
    public void start() {
        if (!enabled) {
            messages.addMessage("SNI tracking is disabled");
            return;
        }
        if (getInterfaceList().isEmpty()) {
            messages.addError("SNI tracking is not available as no NICs were specified (phd.sni.interfaces)");
            return;
        }
        if (!Files.isExecutable(Path.of(tsharkPath))) {
            messages.addError("SNI tracking is not available as tshark was not found at " + tsharkPath);
            return;
        }
        monitorThread = new Thread(this, "tshark-sni-monitor");
        monitorThread.setDaemon(true);
        monitorThread.start();
    }

    // Occurs before @PreDestroy
    @EventListener(ContextClosedEvent.class)
    public void stop() {
        Process p;
        synchronized (processLock) {
            isShuttingDown = true;
            p = process;
        }
        if (p != null) {
            // tshark launches dumpcap to do the capture, so make sure that is stopped too
            List<ProcessHandle> children = p.descendants().toList();
            p.destroy();
            children.forEach(ProcessHandle::destroy);
            try {
                if (!p.waitFor(5, TimeUnit.SECONDS)) {
                    p.destroyForcibly();
                }
            } catch (InterruptedException ignored) {
                p.destroyForcibly();
                Thread.currentThread().interrupt();
            }
            children.stream().filter(ProcessHandle::isAlive).forEach(ProcessHandle::destroyForcibly);
        }
        if (monitorThread != null) {
            monitorThread.interrupt();
        }
    }

    @Override
    public void run() {
        while (!isShuttingDown) {
            runTshark();
            if (isShuttingDown) {
                break;
            }
            messages.addError("tshark stopped, restarting in " + restartDelaySeconds + " seconds");
            try {
                Thread.sleep(TimeUnit.SECONDS.toMillis(restartDelaySeconds));
            } catch (InterruptedException e) {
                break;
            }
        }
    }

    List<String> getInterfaceList() {
        return Arrays.stream(interfaces.split(","))
                .map(String::strip)
                .filter(s -> !s.isEmpty())
                .toList();
    }

    List<String> buildCommand() {
        List<String> command = new ArrayList<>();
        command.add(tsharkPath);
        command.add("-n");          // No name resolution
        command.add("-l");          // Flush output after each packet
        command.add("-Q");          // Only log true errors to stderr
        // Periodically reset the dissection session, otherwise tshark's memory usage grows without bound
        command.add("-M");
        command.add(String.valueOf(sessionResetPackets));
        // Filter is specified before the interfaces so that it applies to all of them
        command.add("-f");
        command.add(captureFilter);
        getInterfaceList().forEach(nic -> {
            command.add("-i");
            command.add(nic);
        });
        command.add("-Y");
        command.add("tls.handshake.type == 1 && tls.handshake.extensions_server_name");
        command.add("-T");
        command.add("fields");
        command.add("-E");
        command.add("separator=/t");
        command.add("-e");
        command.add("ip.src");
        command.add("-e");
        command.add("ip.dst");
        command.add("-e");
        command.add("tls.handshake.extensions_server_name");
        return command;
    }

    private void runTshark() {
        List<String> command = buildCommand();
        messages.addMessage("Starting SNI tracking: " + String.join(" ", command));
        Process tshark;
        synchronized (processLock) {
            // Checked under the lock so that stop() either sees this process or this does not start one
            if (isShuttingDown) {
                return;
            }
            try {
                tshark = new ProcessBuilder(command).start();
                process = tshark;
            } catch (IOException e) {
                messages.addError("Failed to start tshark", e);
                return;
            }
        }

        Thread errorThread = new Thread(() -> {
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(tshark.getErrorStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    if (!line.isBlank()) {
                        messages.addError("tshark: " + line);
                    }
                }
            } catch (IOException ignored) {
            }
        }, "tshark-sni-stderr");
        errorThread.setDaemon(true);
        errorThread.start();

        try (BufferedReader reader = new BufferedReader(new InputStreamReader(tshark.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                processLine(line);
            }
        } catch (IOException e) {
            if (!isShuttingDown) {
                messages.addError("Error reading output from tshark", e);
            }
        }

        try {
            int exitCode = tshark.waitFor();
            if (!isShuttingDown) {
                messages.addError("tshark exited with code " + exitCode);
            }
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
    }

    void processLine(String line) {
        SniObservation.parse(line).ifPresentOrElse(
                observation -> {
                    SourceAndDestinationAddress address =
                            addressFactory.createForSourceAndDestinationAddress(observation.source(), observation.destination());
                    destinationSniLookup.addData(address, observation.sni());
                    sniDataStore.addData(address, observation.sni(), EpochMinuteUtil.now());
                },
                // The output is from the network so strip anything non-printable before logging
                () -> messages.addDebug("Ignoring unexpected tshark output: " + line.replaceAll("[^\\x20-\\x7E]", "?")));
    }
}
