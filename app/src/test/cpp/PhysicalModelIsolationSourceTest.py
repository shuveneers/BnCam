"""The diagnostic covariance prediction is a logging-only API.
Numerical isolation is tested by PhysicalNoisePixelIdentityTest.cpp.
"""
from pathlib import Path
import re

cpp = Path(__file__).resolve().parents[2] / "main/cpp"
callers = []
for path in cpp.rglob("*"):
    if path.suffix not in {".h", ".cpp", ".hpp", ".cc"} or path == cpp/"PhysicalNoisePropagation.h":
        continue
    text = path.read_text(encoding="utf-8")
    assert not re.search(r"\bpredictNoiseOnly\s*\(", text), path
    for hit in re.finditer(r"\bformatNoisePredictionOnly\s*\(", text):
        assert re.search(r"<<\s*(?:bncam::physical::)?$", text[:hit.start()]), path
        callers.append(path)
assert callers == [cpp/"IspCore.cpp"], callers
