package dev.llmgateway.billing;

import dev.llmgateway.mapper.ApiCallLogMapper;
import dev.llmgateway.mapper.QuotaLedgerMapper;
import dev.llmgateway.mapper.SysUserMapper;
import dev.llmgateway.mapper.VirtualApiKeyMapper;
import dev.llmgateway.model.ApiCallLog;
import dev.llmgateway.model.QuotaLedger;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AuditStore {
    private final ApiCallLogMapper logs;
    private final SysUserMapper users;
    private final VirtualApiKeyMapper keys;
    private final QuotaLedgerMapper ledger;

    public AuditStore(ApiCallLogMapper logs, SysUserMapper users, VirtualApiKeyMapper keys, QuotaLedgerMapper ledger) {
        this.logs = logs;
        this.users = users;
        this.keys = keys;
        this.ledger = ledger;
    }

    @Transactional
    public void record(AuditEvent event) {
        if (event.costMicros() < 0) {
            throw new IllegalArgumentException("Audit cost cannot be negative");
        }
        ApiCallLog log = new ApiCallLog();
        log.requestId = event.requestId();
        log.userId = event.userId();
        log.keyId = event.keyId();
        log.channelId = event.channelId();
        log.model = event.model();
        log.promptTokens = event.promptTokens();
        log.completionTokens = event.completionTokens();
        log.costMicros = event.costMicros();
        log.latencyMs = event.latencyMs();
        log.httpStatus = event.httpStatus();
        log.streamMode = event.streamMode();
        log.errorMsg = event.errorMsg();
        log.createdAt = event.createdAt();
        try {
            logs.insert(log);
        } catch (DuplicateKeyException alreadyRecorded) {
            return;
        }
        if (event.costMicros() == 0) {
            return;
        }
        if (users.consume(event.userId(), event.costMicros()) != 1
                || keys.consume(event.keyId(), event.costMicros()) != 1) {
            throw new IllegalStateException("Audit violates a recorded quota limit");
        }
        var user = users.selectById(event.userId());
        QuotaLedger entry = new QuotaLedger();
        entry.requestId = event.requestId();
        entry.userId = event.userId();
        entry.keyId = event.keyId();
        entry.type = "CONSUME";
        entry.deltaMicros = -event.costMicros();
        entry.balanceAfterMicros = user.quotaLimitMicros - user.quotaUsedMicros;
        entry.createdAt = event.createdAt();
        ledger.insert(entry);
    }
}
