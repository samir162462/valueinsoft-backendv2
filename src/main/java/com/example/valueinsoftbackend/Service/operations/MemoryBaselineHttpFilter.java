package com.example.valueinsoftbackend.Service.operations;

import jakarta.servlet.AsyncEvent;
import jakarta.servlet.AsyncListener;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletOutputStream;
import jakarta.servlet.WriteListener;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpServletResponseWrapper;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.FilterWriter;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.Writer;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/** Counts response bytes without retaining or copying the response body. */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 20)
@ConditionalOnProperty(prefix = "vls.memory.baseline", name = "enabled", havingValue = "true")
public class MemoryBaselineHttpFilter extends OncePerRequestFilter {

    private final MemoryBaselineMetrics metrics;

    public MemoryBaselineHttpFilter(MemoryBaselineMetrics metrics) {
        this.metrics = metrics;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String uri = request.getRequestURI();
        return uri.startsWith("/actuator/") || uri.equals("/livez") || uri.equals("/readyz");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        MemoryBaselineMetrics.Sample sample = metrics.start(classify(request));
        CountingResponse wrapped = new CountingResponse(response);
        try {
            filterChain.doFilter(request, wrapped);
        } finally {
            if (request.isAsyncStarted()) {
                request.getAsyncContext().addListener(new CompletionListener(metrics, sample, wrapped));
            } else {
                metrics.finish(sample, wrapped.bytesWritten());
            }
        }
    }

    static MemoryBaselineMetrics.Operation classify(HttpServletRequest request) {
        String value = (request.getRequestURI() + "?" + request.getQueryString()).toLowerCase(Locale.ROOT);
        if (value.contains("/import") || value.contains("upload")) {
            return MemoryBaselineMetrics.Operation.IMPORT;
        }
        if (value.contains("/export") || value.contains("download") || value.contains(".xlsx")
                || value.contains(".xls") || value.contains(".pdf") || value.contains("format=pdf")
                || value.contains("format=xlsx") || value.contains("format=excel")) {
            return MemoryBaselineMetrics.Operation.EXPORT;
        }
        return MemoryBaselineMetrics.Operation.NORMAL;
    }

    private record CompletionListener(MemoryBaselineMetrics metrics,
                                      MemoryBaselineMetrics.Sample sample,
                                      CountingResponse response) implements AsyncListener {
        @Override public void onComplete(AsyncEvent event) { finish(); }
        @Override public void onTimeout(AsyncEvent event) { finish(); }
        @Override public void onError(AsyncEvent event) { finish(); }
        @Override public void onStartAsync(AsyncEvent event) throws IOException {
            event.getAsyncContext().addListener(this);
        }
        private void finish() { metrics.finish(sample, response.bytesWritten()); }
    }

    static final class CountingResponse extends HttpServletResponseWrapper {
        private CountingOutputStream outputStream;
        private PrintWriter writer;
        private CountingWriter countingWriter;

        CountingResponse(HttpServletResponse response) {
            super(response);
        }

        @Override
        public ServletOutputStream getOutputStream() throws IOException {
            if (writer != null) {
                throw new IllegalStateException("getWriter() has already been called");
            }
            if (outputStream == null) {
                outputStream = new CountingOutputStream(super.getOutputStream());
            }
            return outputStream;
        }

        @Override
        public PrintWriter getWriter() throws IOException {
            if (outputStream != null) {
                throw new IllegalStateException("getOutputStream() has already been called");
            }
            if (writer == null) {
                countingWriter = new CountingWriter(super.getWriter(), responseCharset());
                writer = new PrintWriter(countingWriter);
            }
            return writer;
        }

        long bytesWritten() {
            long streamBytes = outputStream == null ? 0 : outputStream.bytesWritten();
            long writerBytes = countingWriter == null ? 0 : countingWriter.bytesWritten();
            return streamBytes + writerBytes;
        }

        private Charset responseCharset() {
            try {
                String encoding = getCharacterEncoding();
                return encoding == null ? StandardCharsets.UTF_8 : Charset.forName(encoding);
            } catch (Exception ignored) {
                return StandardCharsets.UTF_8;
            }
        }
    }

    private static final class CountingOutputStream extends ServletOutputStream {
        private final ServletOutputStream delegate;
        private long bytesWritten;

        private CountingOutputStream(ServletOutputStream delegate) { this.delegate = delegate; }
        long bytesWritten() { return bytesWritten; }
        @Override public boolean isReady() { return delegate.isReady(); }
        @Override public void setWriteListener(WriteListener listener) { delegate.setWriteListener(listener); }
        @Override public void write(int value) throws IOException { delegate.write(value); bytesWritten++; }
        @Override public void write(byte[] bytes, int offset, int length) throws IOException {
            delegate.write(bytes, offset, length);
            bytesWritten += length;
        }
        @Override public void flush() throws IOException { delegate.flush(); }
        @Override public void close() throws IOException { delegate.close(); }
    }

    private static final class CountingWriter extends FilterWriter {
        private final Charset charset;
        private long bytesWritten;

        private CountingWriter(Writer delegate, Charset charset) { super(delegate); this.charset = charset; }
        long bytesWritten() { return bytesWritten; }
        @Override public void write(int value) throws IOException {
            super.write(value);
            bytesWritten += String.valueOf((char) value).getBytes(charset).length;
        }
        @Override public void write(char[] chars, int offset, int length) throws IOException {
            out.write(chars, offset, length);
            bytesWritten += new String(chars, offset, length).getBytes(charset).length;
        }
        @Override public void write(String value, int offset, int length) throws IOException {
            out.write(value, offset, length);
            bytesWritten += value.substring(offset, offset + length).getBytes(charset).length;
        }
    }
}
