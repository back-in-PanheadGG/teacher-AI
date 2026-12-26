package com.teacherai.block1.web;

import com.teacherai.contract.common.ApiResponse;
import com.teacherai.contract.common.BusinessException;
import com.teacherai.contract.common.ErrorCode;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.ConstraintViolationException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.FieldError;
import org.springframework.web.HttpMediaTypeNotAcceptableException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.context.request.async.AsyncRequestNotUsableException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.support.MissingServletRequestPartException;
import org.springframework.web.servlet.HandlerMapping;
import org.springframework.web.servlet.resource.NoResourceFoundException;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;

/**
 * 全局异常拦截器：将业务异常与 Spring MVC 常见异常统一转换为标准 {@link ApiResponse}，
 * 透传 {@code traceId} 与规范 HTTP 状态码，同时避免向外部泄露未受控的系统内部堆栈信息。
 *
 * <p>对于 SSE 建立前抛出的业务/鉴权/校验异常，显式放开内容协商限制并保留真实 HTTP 状态码与 JSON 错误体，
 * 避免仅声明 {@code Accept: text/event-stream} 的客户端把 401/403/404/409 误转为 HTTP 500。</p>
 */
@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    private final ObjectMapper objectMapper;

    public GlobalExceptionHandler() {
        this(JsonMapper.builder().build());
    }

    @Autowired
    public GlobalExceptionHandler(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper == null ? JsonMapper.builder().build() : objectMapper;
    }

    @ExceptionHandler(BusinessException.class)
    public ResponseEntity<ApiResponse<Object>> handleBusinessException(BusinessException ex,
                                                                       HttpServletRequest request,
                                                                       HttpServletResponse response) {
        ErrorCode ec = ex.getErrorCode();
        log.warn("BusinessException [code={}, traceId={}]: {}", ec.getCode(), TraceIdHolder.current(), ex.getMessage());
        return respond(request, response, ec.getHttpStatus(),
                ApiResponse.error(ec, ex.getMessage(), ex.getDetail(), TraceIdHolder.current()));
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ApiResponse<Object>> handleValidationException(MethodArgumentNotValidException ex,
                                                                         HttpServletRequest request,
                                                                         HttpServletResponse response) {
        String msg = ex.getBindingResult().getFieldErrors().stream()
                .map(this::formatFieldError)
                .collect(Collectors.joining("; "));
        return respond(request, response, HttpStatus.BAD_REQUEST.value(),
                ApiResponse.error(ErrorCode.BAD_REQUEST, msg, null, TraceIdHolder.current()));
    }

    @ExceptionHandler({
            ConstraintViolationException.class,
            IllegalArgumentException.class,
            MissingRequestHeaderException.class,
            MissingServletRequestParameterException.class,
            MissingServletRequestPartException.class,
            MethodArgumentTypeMismatchException.class,
            HttpMessageNotReadableException.class
    })
    public ResponseEntity<ApiResponse<Object>> handleBadRequest(Exception ex,
                                                                HttpServletRequest request,
                                                                HttpServletResponse response) {
        return respond(request, response, HttpStatus.BAD_REQUEST.value(),
                ApiResponse.error(ErrorCode.BAD_REQUEST, ex.getMessage(), null, TraceIdHolder.current()));
    }

    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    public ResponseEntity<ApiResponse<Object>> handleUnsupportedMediaType(HttpMediaTypeNotSupportedException ex,
                                                                          HttpServletRequest request,
                                                                          HttpServletResponse response) {
        return respond(request, response, HttpStatus.UNSUPPORTED_MEDIA_TYPE.value(),
                ApiResponse.error(ErrorCode.BAD_REQUEST, "不支持的请求内容类型: " + ex.getContentType(), null, TraceIdHolder.current()));
    }

    @ExceptionHandler(HttpMediaTypeNotAcceptableException.class)
    public ResponseEntity<ApiResponse<Object>> handleNotAcceptable(HttpMediaTypeNotAcceptableException ex,
                                                                   HttpServletRequest request,
                                                                   HttpServletResponse response) {
        return writeDirectJson(response, HttpStatus.NOT_ACCEPTABLE.value(),
                ApiResponse.error(ErrorCode.BAD_REQUEST, "无法满足请求的 Accept 媒体类型协商", null, TraceIdHolder.current()));
    }

    @ExceptionHandler(OptimisticLockingFailureException.class)
    public ResponseEntity<ApiResponse<Object>> handleOptimisticLock(OptimisticLockingFailureException ex,
                                                                    HttpServletRequest request,
                                                                    HttpServletResponse response) {
        return respond(request, response, HttpStatus.CONFLICT.value(),
                ApiResponse.error(ErrorCode.VERSION_CONFLICT, "数据并发更新冲突，请刷新后重试", null, TraceIdHolder.current()));
    }

    @ExceptionHandler(ResourceAccessException.class)
    public ResponseEntity<ApiResponse<Object>> handleResourceAccess(ResourceAccessException ex,
                                                                    HttpServletRequest request,
                                                                    HttpServletResponse response) {
        boolean isTimeout = ex.getCause() instanceof SocketTimeoutException
                || (ex.getMessage() != null && ex.getMessage().toLowerCase(Locale.ROOT).contains("timed out"));
        ErrorCode code = isTimeout ? ErrorCode.MODEL_OR_SANDBOX_TIMEOUT : ErrorCode.UPSTREAM_NETWORK_ERROR;
        String msg = isTimeout ? "上游服务请求超时，请稍后重试" : "上游服务网络不可达或连接中断，请检查网络或服务配置";
        return respond(request, response, code.getHttpStatus(),
                ApiResponse.error(code, msg, null, TraceIdHolder.current()));
    }

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public ResponseEntity<ApiResponse<Object>> handleMaxUploadSize(MaxUploadSizeExceededException ex,
                                                                   HttpServletRequest request,
                                                                   HttpServletResponse response) {
        return respond(request, response, HttpStatus.BAD_REQUEST.value(),
                ApiResponse.error(ErrorCode.UNSUPPORTED_FILE, "上传文件超过大小限制", null, TraceIdHolder.current()));
    }

    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    public ResponseEntity<ApiResponse<Object>> handleMethodNotSupported(HttpRequestMethodNotSupportedException ex,
                                                                        HttpServletRequest request,
                                                                        HttpServletResponse response) {
        return respond(request, response, HttpStatus.METHOD_NOT_ALLOWED.value(),
                ApiResponse.error(ErrorCode.BAD_REQUEST, "不支持的 HTTP 请求方法: " + ex.getMethod(), null, TraceIdHolder.current()));
    }

    @ExceptionHandler(NoResourceFoundException.class)
    public ResponseEntity<ApiResponse<Object>> handleNoResourceFound(NoResourceFoundException ex,
                                                                     HttpServletRequest request,
                                                                     HttpServletResponse response) {
        return respond(request, response, HttpStatus.NOT_FOUND.value(),
                ApiResponse.error(40400, "请求的接口或资源不存在", null, TraceIdHolder.current()));
    }

    // The response stream is already unusable. Writing a JSON error would fail a second time.
    @ExceptionHandler(AsyncRequestNotUsableException.class)
    public void handleClosedStream(AsyncRequestNotUsableException ex) {
        log.debug("Async response closed [traceId={}]: {}", TraceIdHolder.current(), ex.getMessage());
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiResponse<Object>> handleGenericException(Exception ex,
                                                                      HttpServletRequest request,
                                                                      HttpServletResponse response) {
        String traceId = TraceIdHolder.current();
        log.error("Unhandled exception [traceId={}]: {}", traceId, ex.getMessage(), ex);
        return respond(request, response, HttpStatus.INTERNAL_SERVER_ERROR.value(),
                ApiResponse.error(ErrorCode.INTERNAL_ERROR, "系统内部异常，请凭 traceId 联系管理员排查", null, traceId));
    }

    private ResponseEntity<ApiResponse<Object>> respond(HttpServletRequest request,
                                                        HttpServletResponse response,
                                                        int httpStatus,
                                                        ApiResponse<Object> body) {
        if (request != null) {
            request.removeAttribute(HandlerMapping.PRODUCIBLE_MEDIA_TYPES_ATTRIBUTE);
        }
        if (response != null && !response.isCommitted() && !acceptsJson(request)) {
            return writeDirectJson(response, httpStatus, body);
        }
        return ResponseEntity
                .status(HttpStatusCode.valueOf(httpStatus))
                .contentType(MediaType.APPLICATION_JSON)
                .body(body);
    }

    private ResponseEntity<ApiResponse<Object>> writeDirectJson(HttpServletResponse response,
                                                                int httpStatus,
                                                                ApiResponse<Object> body) {
        if (response == null || response.isCommitted()) {
            return null;
        }
        try {
            response.setStatus(httpStatus);
            response.setContentType(MediaType.APPLICATION_JSON_VALUE);
            response.setCharacterEncoding(StandardCharsets.UTF_8.name());
            response.getWriter().write(objectMapper.writeValueAsString(body));
            response.getWriter().flush();
        } catch (IOException ioEx) {
            log.debug("Failed to write direct JSON error response: {}", ioEx.getMessage());
        }
        return null;
    }

    private static boolean acceptsJson(HttpServletRequest request) {
        if (request == null) {
            return true;
        }
        String accept = request.getHeader(HttpHeaders.ACCEPT);
        if (accept == null || accept.isBlank()) {
            return true;
        }
        try {
            List<MediaType> mediaTypes = MediaType.parseMediaTypes(accept);
            if (mediaTypes.isEmpty()) {
                return true;
            }
            for (MediaType mediaType : mediaTypes) {
                if (mediaType.isCompatibleWith(MediaType.APPLICATION_JSON)) {
                    return true;
                }
            }
            return false;
        } catch (IllegalArgumentException ex) {
            return false;
        }
    }

    private String formatFieldError(FieldError err) {
        return err.getField() + ": " + (err.getDefaultMessage() == null ? "invalid" : err.getDefaultMessage());
    }
}
