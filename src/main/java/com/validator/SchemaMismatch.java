package com.validator;

public class SchemaMismatch {

    public String table;
    public String column;
    public String found;
    public String expected;
    public String nullable;
    public String defaultValue;

    public SchemaMismatch(String table, String column, String found, String expected) {
        this.table = table;
        this.column = column;
        this.found = found;
        this.expected = expected;
    }

    public SchemaMismatch(String table, String column, String found, String expected, String nullable, String defaultValue) {
        this.table = table;
        this.column = column;
        this.found = found;
        this.expected = expected;
        this.nullable = nullable;
        this.defaultValue = defaultValue;
    }

    public SchemaMismatch() {}

    public String getTable() { return table; }
    public void setTable(String table) { this.table = table; }
    public String getColumn() { return column; }
    public void setColumn(String column) { this.column = column; }
    public String getFound() { return found; }
    public void setFound(String found) { this.found = found; }
    public String getExpected() { return expected; }
    public void setExpected(String expected) { this.expected = expected; }
    public String getNullable() { return nullable; }
    public void setNullable(String nullable) { this.nullable = nullable; }
    public String getDefaultValue() { return defaultValue; }
    public void setDefaultValue(String defaultValue) { this.defaultValue = defaultValue; }

    public String key() { return table + "." + column; }

    @Override
    public String toString() {
        return "SchemaMismatch{table='" + table + "', column='" + column +
                "', found='" + found + "', expected='" + expected + "'}";
    }
}
