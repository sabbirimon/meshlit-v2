"""Compare the last contiguous F32 row captured at each graph operation."""
import argparse
from array import array
import json
import math
import sys


def rows(stream):
    while line := stream.readline(4096):
        if not line.endswith(b'\n'):
            raise ValueError('invalid trace header')
        name, op, count = line.decode().rstrip('\n').split('\t')
        count = int(count)
        if not 1 <= count <= 200000:
            raise ValueError('invalid trace row size')
        values = array('f')
        values.fromfile(stream, count)
        if sys.byteorder != 'little':
            values.byteswap()
        yield name, op, values


def compare(left, right):
    from itertools import zip_longest
    first = final = None
    sampled = []
    count = 0
    for a, b in zip_longest(rows(left), rows(right)):
        if a is None or b is None or a[:2] != b[:2] or len(a[2]) != len(b[2]):
            raise ValueError('graph traces have different operations or dimensions')
        name, op, x = a
        y = b[2]
        errors = [abs(v-w) for v, w in zip(x, y)]
        if not all(map(math.isfinite, errors)):
            raise ValueError('non-finite activation encountered')
        entry = dict(index=count, name=name, operation=op, values=len(x),
                     max_absolute_error=max(errors), mean_absolute_error=sum(errors)/len(x))
        if first is None and entry['max_absolute_error'] > 0:
            first = entry
        if name.startswith('l_out-') or name == 'result_output':
            sampled.append(entry)
        if name == 'result_output':
            final = [max(range(len(values)), key=values.__getitem__) for values in (x, y)]
        count += 1
    if final is None:
        raise ValueError('missing output logits')
    return dict(sampled_rows=count, first_sampled_difference=first, layer_outputs=sampled, next_tokens=final)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('left', type=argparse.FileType('rb'))
    parser.add_argument('right', type=argparse.FileType('rb'))
    args = parser.parse_args()
    print(json.dumps(compare(args.left, args.right), indent=2, allow_nan=False))
