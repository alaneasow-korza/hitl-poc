# SOLID Refactoring Examples

## Example: Report Generator (ISP Violation)

### Before

```java
// BAD: All report types must implement all methods
interface ReportGenerator {
    void generatePDF();
    void generateExcel();
    void generateCSV();
    void generateHTML();
    void sendByEmail(String recipient);
    void uploadToS3(String bucket);
    void print();
}

class SalesReport implements ReportGenerator {
    public void generatePDF() { /* works */ }
    public void generateExcel() { /* works */ }
    public void generateCSV() { throw new UnsupportedOperationException(); }
    public void generateHTML() { throw new UnsupportedOperationException(); }
    public void sendByEmail(String r) { /* works */ }
    public void uploadToS3(String b) { throw new UnsupportedOperationException(); }
    public void print() { throw new UnsupportedOperationException(); }
}
```

### After

```java
// GOOD: Segregated interfaces
interface PDFExportable {
    byte[] toPDF();
}

interface ExcelExportable {
    byte[] toExcel();
}

interface Emailable {
    void sendTo(String recipient);
}

interface CloudStorable {
    void uploadTo(CloudStorage storage);
}

class SalesReport implements PDFExportable, ExcelExportable, Emailable {
    public byte[] toPDF() { /* implementation */ }
    public byte[] toExcel() { /* implementation */ }
    public void sendTo(String recipient) { /* implementation */ }
}

class InternalMemo implements PDFExportable {
    public byte[] toPDF() { /* implementation */ }
}
```

---

## Benefits Summary

| Before | After |
|--------|-------|
| 450 lines in one file | 10-50 lines per file |
| 1 class, 5 responsibilities | 8+ classes, 1 responsibility each |
| Hardcoded dependencies | Injected abstractions |
| Adding features = modifying code | Adding features = adding classes |
| Untestable | Fully unit-testable |
