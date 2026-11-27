package xyz.melodysky.toolchain.symbols;

import java.util.List;
import java.util.Objects;
import java.util.TreeSet;

public record ExportList(List<ExportedSymbol> symbols, List<ExportedSymbol> requiredSymbols) {
    public ExportList(List<ExportedSymbol> symbols) {
        this(symbols, symbols);
    }

    public ExportList {
        TreeSet<ExportedSymbol> sorted = new TreeSet<>(Objects.requireNonNull(symbols, "symbols"));
        symbols = List.copyOf(sorted);
        requiredSymbols = List.copyOf(new TreeSet<>(requiredSymbols));
        if (!sorted.containsAll(requiredSymbols)) {
            throw new IllegalArgumentException("required exports must be in the allowlist");
        }
    }

    public boolean contains(String symbolName) {
        return symbols.stream().anyMatch(symbol -> symbol.name().equals(symbolName));
    }
}
