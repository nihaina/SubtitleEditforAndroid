"""Print the in-memory delta for the pinned v1.1.0 graph. Requires onnx."""

import base64
import hashlib
from pathlib import Path
import sys

import onnx
from onnx import helper


def main(path: Path) -> None:
    original = path.read_bytes()
    expected = "28b55cf7563209e275809582f9abb169a07ec114ec8a4c51cd3be1714be82c83"
    if hashlib.sha256(original).hexdigest() != expected:
        raise ValueError("Expected the original Fun-ASR-Nano v1.1.0 INT8 prefill graph")

    model = onnx.load_from_string(original)
    nodes = model.graph.node
    index = next(i for i, node in enumerate(nodes) if node.name == "/model/lm_head/MatMul_quant")
    matmul = nodes[index]
    # Keep the quantization scale and zero point over the entire prompt.
    # Move only the final position selection to the quantized activations.
    gather = helper.make_node(
        "Gather", [matmul.input[0], nodes[-1].input[1]], ["last_hidden_quantized"],
        axis=1, name="LastHiddenGather",
    )
    matmul.input[0] = gather.output[0]
    nodes[-2].output[0] = nodes[-1].output[0]
    del nodes[-1]
    nodes.insert(index, gather)
    optimized = model.SerializeToString()

    # Changes outside this range must be limited to the GraphProto size varint.
    start, end = 1_813_420, 1_814_170
    header = bytearray(original[:start])
    header[25] = 0xD3
    head = optimized[start:end - 8]
    if header + head + original[end:] != optimized:
        raise ValueError("Unexpected serialized graph layout")
    print("Optimized SHA-256", hashlib.sha256(optimized).hexdigest())
    print(base64.b64encode(head).decode("ascii"))


if __name__ == "__main__":
    main(Path(sys.argv[1]))
