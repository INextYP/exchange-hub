package dev.exchangehub.app.audit;

import java.util.List;

public record AuditPageResult(List<AuditRecord> items, int page, int size, long totalElements, int totalPages) { }
