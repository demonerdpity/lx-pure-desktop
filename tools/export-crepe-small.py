"""Export MARL CREPE small (pip install h5py onnx). Pass model-small.h5.bz2 and output path."""
import bz2
import hashlib
import io
import sys
from pathlib import Path

import h5py
import onnx
from onnx import helper as h, numpy_helper as nh

# https://raw.githubusercontent.com/marl/crepe/models/model-small.h5.bz2
data = Path(sys.argv[1]).read_bytes()
if hashlib.sha256(data).hexdigest() != '90a6c62c57d35a275df69344dcf510c56110c267465c86816e3d1ee880eefba5':
    raise ValueError('CREPE source checksum mismatch')
weights = h5py.File(io.BytesIO(bz2.decompress(data)))
nodes, params = [], []


def param(layer, key, axes=None):
    name = layer + '_' + key
    value = next(iter(weights[layer].values()))[key + ':0'][()]
    params.append(nh.from_array(value if axes is None else value.transpose(axes), name))
    return name


def op(kind, *args, **kwargs):
    name = kind + str(len(nodes))
    nodes.append(h.make_node(kind, [nodes[-1].output[0] if nodes else 'frames', *args], [name], **kwargs))


op('Unsqueeze', axes=[1, 3])
for i in range(1, 7):
    conv = f'conv{i}'
    bn = conv + '-BN'
    op('Conv', param(conv, 'kernel', (3, 2, 0, 1)), param(conv, 'bias'),
       strides=[4 if i == 1 else 1, 1], auto_pad='SAME_UPPER')
    op('Relu')
    op('BatchNormalization', *(param(bn, k) for k in ('gamma', 'beta', 'moving_mean', 'moving_variance')), epsilon=0.001)
    op('MaxPool', kernel_shape=[2, 1], strides=[2, 1])
# Keras Permute((2, 1, 3)) flattens positions before channels.
op('Transpose', perm=[0, 3, 2, 1])
op('Flatten')
op('Gemm', param('classifier', 'kernel'), param('classifier', 'bias'))
op('Sigmoid')
nodes[-1].output[0] = 'salience'
graph = h.make_graph(nodes, 'crepe-small', [h.make_tensor_value_info('frames', 1, ['batch', 1024])],
                     [h.make_tensor_value_info('salience', 1, ['batch', 360])], params)
model = h.make_model(graph, opset_imports=[h.make_opsetid('', 12)], ir_version=8)
onnx.checker.check_model(model)
onnx.save(model, sys.argv[2])
