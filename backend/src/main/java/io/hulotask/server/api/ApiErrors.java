package io.hulotask.server.api;

import io.hulotask.server.workflow.DefinitionException;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@RestControllerAdvice
public class ApiErrors {
    @ExceptionHandler(IllegalArgumentException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public Map<String, String> invalid(IllegalArgumentException error) { return body(error); }

    public static Map<String, String> body(IllegalArgumentException error) {
        Map<String, String> body = new LinkedHashMap<>();
        body.put("message", String.valueOf(error.getMessage()));
        if (error instanceof DefinitionException definition && definition.taskId() != null) body.put("taskId", definition.taskId());
        return body;
    }
}
