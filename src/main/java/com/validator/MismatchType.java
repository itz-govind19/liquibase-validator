package com.validator;

public enum MismatchType {
    TABLE_MISSING,                 // Expected table does not exist in database
    COLUMN_MISSING,                // Expected column does not exist in table
    TYPE_MISMATCH,                 // Column datatype differs (VARCHAR vs NUMBER, etc.)
    LENGTH_MISMATCH,               // Character length differs (VARCHAR(100) vs VARCHAR(255))
    PRECISION_MISMATCH,            // Numeric precision differs (NUMBER(19,2) vs NUMBER(10,2))
    SCALE_MISMATCH,                // Numeric scale differs (NUMBER(19,2) vs NUMBER(19,4))
    NULLABLE_MISMATCH,             // NULL/NOT NULL constraint differs
    DEFAULT_VALUE_MISMATCH,        // Default value differs (CURRENT_TIMESTAMP, 0, 'N', etc.)

    PRIMARY_KEY_MISSING,           // Primary key constraint is missing
    PRIMARY_KEY_COLUMN_MISMATCH,   // Primary key columns differ from expected definition

    FOREIGN_KEY_MISSING,           // Foreign key constraint is missing
    FOREIGN_KEY_COLUMN_MISMATCH,   // Foreign key source columns differ
    FOREIGN_KEY_REFERENCE_MISMATCH,// Referenced table or columns differ

    UNIQUE_MISSING,                // Unique constraint is missing
    UNIQUE_COLUMN_MISMATCH,        // Columns participating in unique constraint differ

    INDEX_MISSING,                 // Expected index does not exist
    INDEX_COLUMN_MISMATCH,         // Indexed columns differ
    INDEX_TYPE_MISMATCH,           // Index type differs (NORMAL, BITMAP, FUNCTION-BASED, etc.)

    SEQUENCE_MISSING,              // Expected sequence does not exist
    SEQUENCE_INCREMENT_MISMATCH,   // Sequence increment value differs
    SEQUENCE_START_MISMATCH,       // Sequence start value differs
    SEQUENCE_MINVALUE_MISMATCH,    // Sequence minimum value differs
    SEQUENCE_MAXVALUE_MISMATCH,    // Sequence maximum value differs
    SEQUENCE_CACHE_MISMATCH,       // Sequence cache size differs
    SEQUENCE_CYCLE_MISMATCH,       // Sequence cycle/no-cycle setting differs

    CHECK_CONSTRAINT_MISSING,      // Check constraint does not exist
    CHECK_CONSTRAINT_MISMATCH,     // Check condition differs

    TRIGGER_MISSING,               // Expected trigger does not exist

    VIEW_MISSING,                  // Expected view does not exist
    VIEW_DEFINITION_MISMATCH,      // View SQL definition differs

    SYNONYM_MISSING,               // Expected synonym does not exist (Oracle)

    PARTITION_MISMATCH            // Table partitioning strategy differs
}