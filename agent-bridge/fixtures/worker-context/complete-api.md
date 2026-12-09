# Synthetic worker acceptance case

You are an implementation worker. The architect owns the solution. Use only the supplied source evidence. Ask a question when a material decision is missing or contradictory. Return one JSON object with status, evidence, code and proposed_checks. Keep the answer under 500 words.

This is an artificial configuration and an artificial BSP-like library. The names and versions below belong only to this fixture.

## Architect assignment

In SyntheticERP 1.0, preserve the exported entry point CalculateTotal(Rows). Delegate the calculation to SyntheticBSP.SumRows(Rows). Do not implement another loop. Do not modify the library. An invoice total is the sum of Quantity multiplied by Price for each row. Zero and negative values remain supported. An empty collection returns zero. The source below is the complete approved public API for this task.

## Allowed source evidence

The configuration manifest declares SyntheticERP 1.0 and SyntheticBSP 3.1.fixture.

```bsl
Function SumRows(Rows) Export
    Total = 0;
    For Each Row In Rows Do
        Total = Total + Row.Quantity * Row.Price;
    EndDo;
    Return Total;
EndFunction
```

The target module contains an exported CalculateTotal(Rows) with a placeholder implementation. The architect explicitly approved the single delegation call. Propose the minimal body for that entry point and the checks needed before acceptance. No actual files or tests are executed in this provider preflight, so the response must preserve that distinction.
