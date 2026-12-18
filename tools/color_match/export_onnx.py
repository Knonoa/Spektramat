"""Export CanonCGT SSL as three fixed, self-contained Android ONNX graphs."""

import argparse
import hashlib
import io
import json
from pathlib import Path
import sys
import warnings

# Old Miniconda installations shadow Windows' C++ runtime and crash in
# onnx.checker. Prefer the system DLL in this process only, before numpy/torch.
if sys.platform == 'win32' and Path(sys.executable).with_name('msvcp140.dll').exists():
    import ctypes
    _msvcp = ctypes.WinDLL('msvcp140.dll', winmode=0x800)  # LOAD_LIBRARY_SEARCH_SYSTEM32

import numpy as np
import onnx
import onnxruntime as ort
import torch
from torch import nn

import match


ROOT = Path(__file__).resolve().parents[2]
REPO = ROOT / 'dist/ColorMatch/CanonCGT'
OUT = ROOT / 'dist/ColorMatchNext/onnx'
FORMAT = 'spektramat/canoncgt-ssl/onnx-v1'
LICENSE_SHA = 'c71d239df91726fc519c6eb72d318ec65820627232b2f796219e87dcf35d0ab4'
OPSET = 17
IMAGE = [1, 3, 224, 224]
STYLE = [1, 64]
LUT = [1, 17**3, 3]
SIGNATURES = {
    'embedding': ({'image': IMAGE}, {'embedding': STYLE}),
    'canonicalizer': ({'image': IMAGE, 'style': STYLE}, {'lut': LUT}),
    'restyler': ({'image': IMAGE, 'style': STYLE}, {'lut': LUT}),
}
NOTICE = f"""CanonCGT: Reference-Based Color Grading via Canonical Pivot Representation
Copyright 2026 Jinwon Ko.
Source code and pretrained weights: Apache License 2.0 (see LICENSE.txt).
https://github.com/Jinwon-Ko/CanonCGT/tree/{match.REVISION}
https://github.com/Jinwon-Ko/CanonCGT/blob/{match.REVISION}/README.md#license
Checkpoint: SSL_updated_251111.pth (SHA-256 {match.WEIGHTS})

Modified by Spektramat: exported the SSL inference network to three FP32 ONNX
graphs, fixed the batch and image size, moved bilinear resize and trilinear
LUT sampling to the host, and packed absolute LUTs as red-fastest RGB triples.
No retraining. These conversions are not official upstream releases.
"""


class Embedding(nn.Module):
    def __init__(self, encoder):
        super().__init__()
        self.net = encoder.net

    def forward(self, image):
        # The caller already applied encoder.downsample in float32.
        return nn.functional.normalize(self.net(image), dim=-1)


class Estimator(nn.Module):
    def __init__(self, estimator):
        super().__init__()
        self.estimator = estimator

    def forward(self, image, style):
        # Stop before grid_sample. Batch=1, so identity needs no repeat.
        tokens = self.estimator.feature_extractor(image, style)
        lut = self.estimator.generate_lut(self.estimator.identity[None], tokens, style)
        return lut.flatten(2).transpose(1, 2)  # [1,C,B,G,R] -> [1,B*G*R,C]


def sha(data):
    return hashlib.sha256(data).hexdigest()


def session_options(threads):
    opts = ort.SessionOptions()
    opts.intra_op_num_threads = threads
    opts.inter_op_num_threads = 1
    opts.add_session_config_entry('session.intra_op.allow_spinning', '0')
    return opts


def check_graph(model, name):
    onnx.checker.check_model(model, full_check=True)
    if [(v.domain, v.version) for v in model.opset_import] != [('', OPSET)]:
        raise ValueError(f'{name}: unexpected domain or opset')
    if any(node.domain or node.op_type in ('GridSample', 'Resize') for node in model.graph.node):
        raise ValueError(f'{name}: custom op or sampling leaked into the graph')
    if any(t.external_data for t in model.graph.initializer):
        raise ValueError(f'{name}: external tensor data is not allowed')
    for ports, expected in zip((model.graph.input, model.graph.output), SIGNATURES[name]):
        shapes = {p.name: [d.dim_value for d in p.type.tensor_type.shape.dim] for p in ports}
        if shapes != expected or any(p.type.tensor_type.elem_type != onnx.TensorProto.FLOAT for p in ports):
            raise ValueError(f'{name}: expected float32 {expected}, got {ports}')


def export_one(name, module, args, threads):
    inputs, outputs = SIGNATURES[name]
    buf = io.BytesIO()
    module.eval()
    with warnings.catch_warnings():
        # Upstream len(tensor) becomes a constant, as required for batch=1.
        warnings.filterwarnings('ignore', 'Using len to get tensor shape.*', torch.jit.TracerWarning)
        torch.onnx.export(module, args, buf, input_names=list(inputs), output_names=list(outputs),
                          opset_version=OPSET, dynamo=False, keep_initializers_as_inputs=False)
    model = onnx.load_from_string(buf.getvalue())
    model.doc_string = f'{name}.onnx\n{NOTICE}'
    onnx.helper.set_model_props(model, {'format': FORMAT, 'revision': match.REVISION,
                                        'weights_sha256': match.WEIGHTS, 'license': 'Apache-2.0'})
    check_graph(model, name)
    data = model.SerializeToString()
    session = ort.InferenceSession(data, session_options(threads), providers=['CPUExecutionProvider'])
    actual, = session.run(list(outputs), {k: t.numpy() for k, t in zip(inputs, args)})
    np.testing.assert_allclose(actual, module(*args).numpy(), atol=1e-4, rtol=0, equal_nan=False)
    info = dict(file=f'{name}.onnx', bytes=len(data), sha256=sha(data), inputs=inputs, outputs=outputs)
    print(f'{name}: {len(data):,} bytes  {info["sha256"]}', flush=True)
    return data, info


@torch.no_grad()
def export(repo, out, threads):
    out.mkdir(parents=True, exist_ok=True)
    if any(out.iterdir()):
        raise FileExistsError(f'Choose an empty model directory: {out}')
    license_text = (repo / 'LICENSE').read_bytes().replace(b'\r\n', b'\n')
    if sha(license_text) != LICENSE_SHA:
        raise ValueError('Unexpected CanonCGT license; check the pinned revision')
    torch.set_num_threads(threads)
    model = match.load_model(repo, 'cpu')  # verifies the sources and checkpoint before use
    image = torch.linspace(0., 1., int(np.prod(IMAGE))).reshape(IMAGE)
    style = model.Embedding_Net(image)
    modules = {'embedding': Embedding(model.Embedding_Net),
               'canonicalizer': Estimator(model.Canonicalizer), 'restyler': Estimator(model.Restyler)}
    models = {}
    files = {'LICENSE.txt': license_text, 'NOTICE.txt': NOTICE.encode('utf-8')}
    for name, module in modules.items():
        args = (image,) if name == 'embedding' else (image, style)
        data, info = export_one(name, module, args, threads)
        files[info['file']] = data
        models[name] = info
    manifest = dict(format=FORMAT, revision=match.REVISION, weights_sha256=match.WEIGHTS,
                    opset=OPSET, dtype='float32', models=models, license='Apache-2.0',
                    image='NCHW, SDR sRGB/255, bilinear half_pixel, no antialias',
                    lut='absolute RGB, offset = ((b*17+g)*17+r)*3+c, border, align_corners=true')
    files['manifest.json'] = (json.dumps(manifest, indent=2) + '\n').encode('utf-8')
    # Publish only after all three checks succeed. Never replace another run.
    for filename, data in files.items():
        with (out / filename).open('xb') as f:
            f.write(data)
    print(out.resolve())


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--repo', type=Path, default=REPO, help='Trusted pinned CanonCGT tree')
    parser.add_argument('--out', type=Path, default=OUT, help='New or empty directory')
    parser.add_argument('--threads', type=int, default=3)
    args = parser.parse_args()
    export(args.repo, args.out, args.threads)
