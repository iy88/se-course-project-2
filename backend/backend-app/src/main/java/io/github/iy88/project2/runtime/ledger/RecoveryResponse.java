package io.github.iy88.project2.runtime.ledger;

import io.github.iy88.project2.account.admin.AdminAccountLifecycleController;
import io.github.iy88.project2.core.recovery.RecoveryChange;
import io.github.iy88.project2.material.web.MaterialTakedownController;
import java.util.UUID;
import org.springframework.core.MethodParameter;
import org.springframework.http.MediaType;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.http.server.ServletServerHttpRequest;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyAdvice;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

@RestControllerAdvice(assignableTypes = {AdminAccountLifecycleController.class, MaterialTakedownController.class})
public class RecoveryResponse implements ResponseBodyAdvice<Object> {
    private static final String KEY = RecoveryResponse.class.getName();
    private final RecoveryJournal journal;
    private final JsonMapper mapper;

    RecoveryResponse(RecoveryJournal journal, JsonMapper mapper) {
        this.journal = journal;
        this.mapper = mapper;
    }

    static void record(RecoveryChange change) {
        var request = RequestContextHolder.getRequestAttributes();
        if (request != null) {
            request.setAttribute(KEY, change.operationId(), RequestAttributes.SCOPE_REQUEST);
        }
    }

    @Override
    public boolean supports(MethodParameter method, Class<? extends HttpMessageConverter<?>> converter) {
        return true;
    }

    @Override
    public Object beforeBodyWrite(Object body, MethodParameter method, MediaType type,
            Class<? extends HttpMessageConverter<?>> converter, ServerHttpRequest request, ServerHttpResponse response) {
        if (body != null && request instanceof ServletServerHttpRequest servlet
                && servlet.getServletRequest().getAttribute(KEY) instanceof UUID operation) {
            ObjectNode result = mapper.valueToTree(body);
            result.put("recoveryOperationId", operation.toString());
            result.put("recoveryConfirmation", journal.confirmation(operation));
            return result;
        }
        return body;
    }
}
