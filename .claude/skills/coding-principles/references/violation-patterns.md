# SOLID Violation Detection Patterns

## Single Responsibility Principle (SRP) Violations

### Pattern 1: God Class

**Indicators**:
- File size > 300 lines
- More than 10 public methods
- Multiple unrelated data fields
- Class handles I/O, business logic, and data persistence

**Detection Regex**:
```regex
# Find classes with large bodies (Java)
class\s+\w+\s*\{[\s\S]{3000,}\}
```

### Pattern 2: Mixed Abstraction Levels

**Indicators**:
- Method contains both high-level orchestration and low-level details
- Single method handles HTTP, business logic, and database
- One controller/service method mixes parsing, calculation, persistence, and notification

---

## Open/Closed Principle (OCP) Violations

### Pattern 1: Type Switching

**Indicators**:
- Switch/if-else on type field
- Adding new types requires modifying existing code

**Example Violation** (Java):
```java
// BAD: Must modify for each new shape
public class AreaCalculator {
    public double calculate(Shape shape) {
        if (shape.type.equals("circle")) {
            return Math.PI * shape.radius * shape.radius;
        } else if (shape.type.equals("rectangle")) {
            return shape.width * shape.height;
        } else if (shape.type.equals("triangle")) {
            return 0.5 * shape.base * shape.height;
        }
        throw new IllegalArgumentException("Unknown shape");
    }
}
```

**Refactored**:
```java
// GOOD: Open for extension, closed for modification
public interface Shape {
    double calculateArea();
}

public class Circle implements Shape {
    private final double radius;

    @Override
    public double calculateArea() {
        return Math.PI * radius * radius;
    }
}

public class Rectangle implements Shape {
    private final double width, height;

    @Override
    public double calculateArea() {
        return width * height;
    }
}
```

### Pattern 2: Hardcoded Strategies

**Indicators**:
- Algorithm variations in if/else blocks
- Configuration changes require code changes

---

## Liskov Substitution Principle (LSP) Violations

### Pattern 1: Strengthening Preconditions or Weakening Postconditions

**Indicators**:
- Subclass overrides a method to throw an exception its parent doesn't declare
- Subclass changes side effects in ways callers of the parent don't expect
- Setter on a subclass mutates additional state that callers of the parent contract wouldn't anticipate

### Pattern 2: Empty Implementations

**Indicators**:
- Methods that throw `UnsupportedOperationException`
- Methods with empty bodies in subclasses
- Subclasses that override methods to do nothing

---

## Interface Segregation Principle (ISP) Violations

### Pattern 1: Fat Interfaces

**Indicators**:
- Interface with many unrelated methods
- Implementers throw `UnsupportedOperationException` for methods they can't honor
- Implementing class is forced to implement methods the type doesn't need

---

## Dependency Inversion Principle (DIP) Violations

### Pattern 1: Direct Instantiation

**Indicators**:
- High-level class uses `new ConcreteService()` inside its body instead of accepting an injected abstraction
- Service classes depend on concrete framework/SDK clients rather than ports/interfaces
- Constructors hard-wire concrete dependencies, making swap and unit-testing impossible

---

## Detection Scripts

### Find Large Java Files (Bash)
```bash
find . -name "*.java" | xargs wc -l | sort -rn | head -20
```

### Find Type Switches in Java
```bash
grep -rn -E "instanceof|switch\s*\(.*\.type" --include="*.java"
```

### Find `new` of Likely Infrastructure Inside Services
```bash
grep -rn -E "new\s+(\w+Client|\w+Repository|\w+Gateway|\w+Mailer|\w+Database)\b" --include="*.java" src/main/java
```
