package dev.venkat.ledgerforge.api;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import java.math.BigDecimal;
import java.util.UUID;

public final class Requests {
    private Requests() {}
    public record CreateAccount(@NotBlank @Pattern(regexp="[A-Z]{3}") String currency) {}
    public record Transfer(@NotNull UUID sourceAccountId, @NotNull UUID destinationAccountId,
            @NotNull @DecimalMin(value="0.01") @Digits(integer=17, fraction=2) BigDecimal amount) {}
    public enum Direction { CREDIT, DEBIT }
    public record Entry(@NotNull Direction direction,
            @NotNull @DecimalMin(value="0.01") @Digits(integer=17, fraction=2) BigDecimal amount) {}
}
