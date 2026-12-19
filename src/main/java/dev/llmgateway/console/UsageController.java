package dev.llmgateway.console;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import dev.llmgateway.auth.ConsolePrincipal;
import dev.llmgateway.config.ApiException;
import dev.llmgateway.mapper.ApiCallLogMapper;
import dev.llmgateway.model.ApiCallLog;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api")
public class UsageController {
    private final ApiCallLogMapper logs;

    public UsageController(ApiCallLogMapper logs) {
        this.logs = logs;
    }

    @GetMapping("/stats/overview")
    UsageTotals overview(@RequestAttribute(ConsolePrincipal.ATTRIBUTE) ConsolePrincipal actor,
                         @RequestParam(required = false) Long userId, @RequestParam(required = false) Long keyId,
                         @RequestParam(required = false) String model) {
        Long owner = actor.scope(userId);
        UsageTotals totals = logs.totals(owner, keyId, model);
        totals.byModel = logs.byModel(owner, keyId, model);
        return totals;
    }

    @GetMapping("/logs")
    LogPage logs(@RequestAttribute(ConsolePrincipal.ATTRIBUTE) ConsolePrincipal actor,
                 @RequestParam(required = false) Long userId, @RequestParam(required = false) Long keyId,
                 @RequestParam(required = false) String model, @RequestParam(defaultValue = "1") int page,
                 @RequestParam(defaultValue = "20") int size) {
        if (page < 1 || size < 1 || size > 100) {
            throw ApiException.invalid("page must be positive and size must be between 1 and 100");
        }
        Long owner = actor.scope(userId);
        var filter = new QueryWrapper<ApiCallLog>().eq(owner != null, "user_id", owner)
                .eq(keyId != null, "key_id", keyId).eq(model != null, "model", model);
        long total = logs.selectCount(filter);
        long offset = (page - 1L) * size;
        List<ApiCallLog> items = offset >= total ? List.of() : logs.selectList(filter
                .orderByDesc("created_at", "id").last("LIMIT " + size + " OFFSET " + offset));
        return new LogPage(items, total, page, size);
    }

    record LogPage(List<ApiCallLog> items, long total, int page, int size) {}
}
