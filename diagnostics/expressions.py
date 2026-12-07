"""Bounded arithmetic interpretation of source conversions; no eval/exec."""
import ast
import math
import operator

def remainder(left, right):
    # Match dividend-signed remainder in the GM source language. Python's %
    # differs for negative operands. Retain exact integers where possible.
    if right == 0:
        raise ZeroDivisionError()
    if type(left) is int and type(right) is int:
        quotient = abs(left) // abs(right)
        if (left < 0) != (right < 0):
            quotient = -quotient
        return left - quotient * right
    return math.fmod(left, right)


OPS = {ast.Add: operator.add, ast.Sub: operator.sub, ast.Mult: operator.mul, ast.Div: operator.truediv, ast.Mod: remainder}


def parse(expression):
    if not isinstance(expression, str) or not 1 <= len(expression) <= 256:
        raise ValueError("Conversion expression outside bounds")
    try:
        tree = ast.parse(expression.replace("[value]", "x"), mode="eval")
    except SyntaxError as error:
        raise ValueError("Invalid conversion expression") from error
    if len(list(ast.walk(tree))) > 64:
        raise ValueError("Conversion expression too complex")
    def check(node, depth=0):
        if depth > 16:
            raise ValueError("Conversion expression too deep")
        if isinstance(node, ast.Expression):
            check(node.body, depth + 1)
        elif isinstance(node, ast.Constant):
            if type(node.value) not in (int, float) or not math.isfinite(node.value) or abs(node.value) > 1e12:
                raise ValueError("Invalid conversion constant")
        elif isinstance(node, ast.Name) and node.id == "x":
            pass
        elif isinstance(node, ast.BinOp) and type(node.op) in OPS:
            check(node.left, depth + 1)
            check(node.right, depth + 1)
        elif isinstance(node, ast.UnaryOp) and isinstance(node.op, (ast.USub, ast.UAdd)):
            check(node.operand, depth + 1)
        else:
            raise ValueError("Unsupported conversion syntax")
    check(tree)
    return tree


def evaluate(expression, raw):
    tree = parse(expression)
    if type(raw) not in (int, float) or not math.isfinite(raw) or abs(raw) > 2**64:
        raise ValueError("Raw conversion value outside bounds")
    def visit(node):
        if isinstance(node, ast.Constant):
            result = node.value
        elif isinstance(node, ast.Name):
            result = raw
        elif isinstance(node, ast.UnaryOp):
            result = (-1 if isinstance(node.op, ast.USub) else 1) * visit(node.operand)
        else:
            try:
                result = OPS[type(node.op)](visit(node.left), visit(node.right))
            except (ZeroDivisionError, OverflowError, ValueError) as error:
                raise ValueError("Conversion arithmetic failed") from error
        if not math.isfinite(result) or abs(result) > 1e100:
            raise ValueError("Conversion result outside bounds")
        return result
    return visit(tree.body)
