package com.validator;

public class SchemaMismatch {

    private String table;
    private String column;
    private String found;
    private String expected;
    private MismatchType mismatchType;

    public SchemaMismatch(String table, String column, String found, String expected, MismatchType mismatchType) {
        this.table = table;
        this.column = column;
        this.found = found;
        this.expected = expected;
        this.mismatchType = mismatchType;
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
    public MismatchType getMismatchType() { return mismatchType; }
    public void setMismatchType(MismatchType mismatchType) { this.mismatchType = mismatchType; }

    public String key() { return table + "." + column; }

    @Override
    public String toString() {
        return "SchemaMismatch{table='" + table + "', column='" + column +
                "', found='" + found + "', expected='" + expected +
                "', type=" + mismatchType + "}";
    }
}
