/*
 * Copyright 2026 Riigi Infosüsteemi Amet
 *
 * Licensed under the EUPL, Version 1.1 or – as soon they will be approved by
 * the European Commission - subsequent versions of the EUPL (the "Licence");
 * You may not use this work except in compliance with the Licence.
 * You may obtain a copy of the Licence at:
 *
 * https://joinup.ec.europa.eu/software/page/eupl
 *
 * Unless required by applicable law or agreed to in writing, software distributed under the Licence is
 * distributed on an "AS IS" basis,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the Licence for the specific language governing permissions and limitations under the Licence.
 */

package ee.openeid.siva.webapp;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.IThrowableProxy;
import ch.qos.logback.core.read.ListAppender;
import ee.openeid.siva.validation.security.zip.TestZipBuilder;
import ee.openeid.siva.webapp.utils.TestJsonUtils;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import static ee.openeid.siva.validation.security.zip.StrictZipTestArchives.ascii;

final class StrictZipRestTestSupport {

    static final String MALFORMED_DOCUMENT_RESPONSE =
            "{\"requestErrors\":[{\"key\":\"document\",\"message\":\"Document malformed or not matching documentType\"}]}";
    static final String ASICS_MEDIA_TYPE = "application/vnd.etsi.asic-s+zip";

    private static final HttpClient HTTP_CLIENT = HttpClient.newHttpClient();

    private StrictZipRestTestSupport() {
    }

    static HttpResponse<String> validate(int port, String filename, byte[] document)
            throws IOException, InterruptedException {
        return postValidationRequest(port, Map.of(
                "filename", filename,
                "document", Base64.getEncoder().encodeToString(document)
        ));
    }

    static HttpResponse<String> validate(int port, String filename, byte[] document, String reportType)
            throws IOException, InterruptedException {
        return postValidationRequest(port, Map.of(
                "filename", filename,
                "document", Base64.getEncoder().encodeToString(document),
                "reportType", reportType
        ));
    }

    private static HttpResponse<String> postValidationRequest(int port, Map<String, Object> validationRequest)
            throws IOException, InterruptedException {
        String requestBody = TestJsonUtils.toJsonString(validationRequest);
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/validate"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(requestBody, StandardCharsets.UTF_8))
                .build();
        return HTTP_CLIENT.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    static byte[] archiveWithEntries(int entryCount) {
        TestZipBuilder zip = new TestZipBuilder();
        for (int i = 0; i < entryCount; i++) {
            zip.stored("made-up-entry-" + i + ".txt", ascii("content " + i));
        }
        return zip.build();
    }

    static byte[] asicsAround(String dataFileName, byte[] dataFile) {
        TestZipBuilder zip = new TestZipBuilder();
        zip.stored("mimetype", ascii(ASICS_MEDIA_TYPE));
        zip.stored(dataFileName, dataFile);
        return zip.build();
    }

    static final class LogCapture implements AutoCloseable {

        static final String GENERIC_SERVICE_LOGGER = "ee.openeid.validation.service.generic.GenericValidationService";
        private static final String APPLICATION_LOGGERS = "ee.openeid.";

        private final Logger rootLogger = (Logger) LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME);
        private final Logger genericServiceLogger = (Logger) LoggerFactory.getLogger(GENERIC_SERVICE_LOGGER);
        private final ListAppender<ILoggingEvent> appender = new ListAppender<>();
        private final boolean genericServiceLoggerWasAdditive = genericServiceLogger.isAdditive();

        static LogCapture start() {
            LogCapture capture = new LogCapture();
            capture.appender.list = new CopyOnWriteArrayList<>();
            capture.appender.start();
            capture.rootLogger.addAppender(capture.appender);
            capture.genericServiceLogger.addAppender(capture.appender);
            capture.genericServiceLogger.setAdditive(false);
            return capture;
        }

        List<ILoggingEvent> events() {
            return List.copyOf(appender.list);
        }

        List<ILoggingEvent> applicationEvents() {
            return events().stream().filter(event -> event.getLoggerName().startsWith(APPLICATION_LOGGERS)).toList();
        }

        List<String> texts() {
            List<String> texts = new ArrayList<>();
            for (ILoggingEvent event : events()) {
                texts.add(String.valueOf(event.getFormattedMessage()));
                for (IThrowableProxy cause = event.getThrowableProxy(); cause != null; cause = cause.getCause()) {
                    texts.add(String.valueOf(cause.getMessage()));
                }
            }
            return texts;
        }

        List<ILoggingEvent> warningsAndErrors() {
            return events().stream().filter(event -> event.getLevel().isGreaterOrEqual(Level.WARN)).toList();
        }

        List<String> genericServiceErrors() {
            return events().stream()
                    .filter(event -> event.getLevel() == Level.ERROR)
                    .filter(event -> event.getLoggerName().equals(GENERIC_SERVICE_LOGGER))
                    .map(ILoggingEvent::getFormattedMessage)
                    .toList();
        }

        @Override
        public void close() {
            genericServiceLogger.setAdditive(genericServiceLoggerWasAdditive);
            genericServiceLogger.detachAppender(appender);
            rootLogger.detachAppender(appender);
            appender.stop();
        }
    }

}
