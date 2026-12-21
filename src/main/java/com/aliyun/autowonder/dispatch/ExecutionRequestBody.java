package com.aliyun.autowonder.dispatch;

import javax.servlet.*;
import javax.servlet.http.*;
import java.io.*;
import java.nio.charset.StandardCharsets;

/** Bounded buffering only for the explicit P3 authority routes, including chunked bodies. */
public final class ExecutionRequestBody {
    public static final int MAX_BYTES=16384;
    private ExecutionRequestBody() {}
    public static HttpServletRequest bounded(HttpServletRequest request,HttpServletResponse response) throws IOException {
        return bounded(request,response,MAX_BYTES);
    }
    public static HttpServletRequest bounded(HttpServletRequest request,HttpServletResponse response,int maximum) throws IOException {
        if(maximum<1||maximum>4*1024*1024)throw new IllegalArgumentException("invalid authority request bound");
        if(request.getContentLengthLong()>maximum) { response.setStatus(413); return null; }
        byte[] body=request.getInputStream().readNBytes(maximum+1);
        if(body.length>maximum) { response.setStatus(413); return null; }
        return new HttpServletRequestWrapper(request) {
            @Override public ServletInputStream getInputStream() {
                var input=new ByteArrayInputStream(body);
                return new ServletInputStream() {
                    public int read() { return input.read(); }
                    public boolean isFinished() { return input.available()==0; }
                    public boolean isReady() { return true; }
                    public void setReadListener(ReadListener listener) { throw new IllegalStateException("synchronous authority request only"); }
                };
            }
            @Override public BufferedReader getReader() { return new BufferedReader(new InputStreamReader(getInputStream(),StandardCharsets.UTF_8)); }
        };
    }
}
