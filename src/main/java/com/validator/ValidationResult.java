package com.validator;

import org.hibernate.boot.Metadata;
import java.util.List;

public class ValidationResult {
    public final List<SchemaMismatch> mismatches;
    public final Metadata metadata;

    public ValidationResult(List<SchemaMismatch> mismatches, Metadata metadata) {
        this.mismatches = mismatches;
        this.metadata = metadata;
    }
}
