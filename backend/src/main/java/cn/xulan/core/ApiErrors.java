package cn.xulan.core;

import jakarta.servlet.http.HttpServletRequest;
import java.util.*;
import org.slf4j.*;
import org.springframework.dao.*;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.BindException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.*;
import org.springframework.web.servlet.resource.NoResourceFoundException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

@RestControllerAdvice
public class ApiErrors {
    private static final Logger LOG=LoggerFactory.getLogger(ApiErrors.class);
    @ExceptionHandler(Exception.class)
    public ResponseEntity<Row> handle(Exception ex,HttpServletRequest request) {
        String trace=Objects.toString(request.getAttribute("traceId"),UUID.randomUUID().toString());
        Failure f=switch(ex) {
            case Failure failure -> failure;
            case MaxUploadSizeExceededException overflow -> new Failure(413,"TOO_LARGE","文件超过允许大小");
            case MultipartException ignored -> Failure.bad("请检查上传文件与表单");
            case DuplicateKeyException ignored -> Failure.conflict("DUPLICATE","编号或记录重复，请检查后重试");
            case DataIntegrityViolationException ignored -> Failure.conflict("DATA_CONFLICT","数据格式有误或存在正在使用的关联，请检查");
            case ConcurrencyFailureException ignored -> Failure.stale();
            case HttpMessageNotReadableException unreadable -> unreadable.getMostSpecificCause() instanceof Failure failure
                ? failure : Failure.bad("参数格式有误，请核对输入和日期格式");
            case NoResourceFoundException ignored -> Failure.missing();
            case HttpRequestMethodNotSupportedException ignored -> new Failure(405,"METHOD","请求方法不支持");
            case MissingServletRequestParameterException ignored -> Failure.bad("请补充必要参数");
            case MethodArgumentTypeMismatchException ignored -> Failure.bad("参数格式无效");
            case BindException ignored -> Failure.bad("请检查必填内容与格式");
            default -> {
                var frame=Arrays.stream(ex.getStackTrace()).filter(el->el.getClassName().startsWith("cn.xulan.")).findFirst();
                Throwable root=org.springframework.core.NestedExceptionUtils.getMostSpecificCause(ex);
                String code=root instanceof java.sql.SQLException sql?sql.getSQLState()+"/"+sql.getErrorCode():"-";
                LOG.error("Request {} failed with {} ({}) at {}",trace,ex.getClass().getSimpleName(),code,frame.orElse(null));
                yield new Failure(500,"INTERNAL","操作暂时无法完成，请稍后重试");
            }
        };
        Row error=Row.of("code",f.code,"message",f.getMessage(),"traceId",trace);
        if (ex instanceof BindException validation) {
            Row fields=new Row();
            validation.getFieldErrors().forEach(e->fields.putIfAbsent(e.getField(),"请检查该字段"));
            error.put("fields",fields);
        }
        var response=ResponseEntity.status(f.status);
        if(f.status==429)response.header("Retry-After","60");
        return response.body(error);
    }
}
