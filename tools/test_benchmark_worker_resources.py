"""Controls for the balanced resource-profile comparison and selection rule."""

import importlib.util
from pathlib import Path
import unittest
import tempfile

spec = importlib.util.spec_from_file_location("resource_benchmark", Path(__file__).with_name("benchmark-worker-resources.py"))
benchmark = importlib.util.module_from_spec(spec)
spec.loader.exec_module(benchmark)


class ResourceBenchmarkTest(unittest.TestCase):
    def test_default_series_stays_four_profiles_and_high_memory_is_explicit(self):
        self.assertEqual(("A", "B", "C", "D"), benchmark.DEFAULT_PROFILES)
        self.assertEqual(12288, benchmark.PROFILES["F"]["heap_mb"])
        self.assertEqual({"heap_mb": 12288, "processors": 2, "initial_heap_mb": 12288},
                         benchmark.PROFILES["H"])

    def test_gc_summary_counts_pause_summaries_once(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "gc.log"
            path.write_text("[0.001s][info][gc] Using G1\n"
                            "[1.000s][info][gc,start] GC(0) Pause Young\n"
                            "[1.012s][info][gc] GC(0) Pause Young 300M->120M(1024M) 12.500ms\n"
                            "[1.013s][info][gc,cpu] GC(0) User=0.01s Sys=0.00s Real=0.01s\n"
                            "[2.000s][info][gc] GC(1) Concurrent Mark Cycle 150.000ms\n"
                            "[3.000s][info][gc] GC(2) Pause Full 500M->100M(1024M) 40.000ms\n",
                            encoding="utf-8")
            report = benchmark.gc_summary(path)
            self.assertEqual("G1", report["collector"])
            self.assertEqual(2, report["pause_count"])
            self.assertEqual(1, report["full_gc_count"])
            self.assertEqual(52.5, report["pause_total_ms"])
            self.assertEqual(40, report["longest_pause_ms"])

    def test_explicit_subset_requires_both_repeats_of_each_selected_profile(self):
        rows = [row for row in self.rows() if row["profile"] in {"A", "D"}]
        summary = benchmark.summarize(rows, {name: benchmark.PROFILES[name] for name in ["A", "D"]})
        self.assertEqual(2, len(summary["profiles"]))
        with self.assertRaises(ValueError):
            benchmark.summarize(rows[:-1], {name: benchmark.PROFILES[name] for name in ["A", "D"]})

    def rows(self):
        timings = {"A": (100, 2000), "B": (80, 3000), "C": (84, 1900), "D": (95, 2200)}
        return [{"profile": name, "status": "passed", "wall_ms": timing,
                 "startup_to_tools_ms": timing / 2, "peak_working_set_bytes": memory,
                 "available_at_end_bytes": 10000}
                for name, (timing, memory) in timings.items() for _ in range(2)]

    def test_prefers_smaller_memory_within_declared_time_margin(self):
        summary = benchmark.summarize(self.rows())
        self.assertEqual("C", summary["preferred_profile"])
        self.assertEqual(4, len(summary["profiles"]))

    def test_incomplete_or_failed_series_cannot_select_a_profile(self):
        with self.assertRaises(ValueError):
            benchmark.summarize(self.rows()[:-1])
        rows = self.rows()
        rows[0]["status"] = "failed"
        with self.assertRaises(ValueError):
            benchmark.summarize(rows)


if __name__ == "__main__":
    unittest.main()
