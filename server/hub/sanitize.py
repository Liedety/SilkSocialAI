"""Reasoning separation and control-token cleanup for model output (streaming and non-streaming)."""

import re
from typing import Tuple

# Chat-template control tokens that small models sometimes emit as plain text.
_CONTROL_TOKEN_RE = re.compile(
    r"(?:"
    r"<\s*\|\s*(?:turn|im_start|im_end|eot_id|endoftext|begin_of_sentence|end_of_sentence|start_header_id|end_header_id|pad|bos|eos)\s*\|?\s*>(?:system|user|assistant|model|thought)?[ \t]*\n?"
    r"|<\s*(?:turn|im_end|eot_id|endoftext)\s*\|>"
    r"|<\s*\|\s*channel\s*>"
    r"|<\s*channel\s*\|>"
    r"|<\s*\|\s*thought\s*>"
    r"|<\s*thought\s*\|>"
    r"|<\s*(?:start_of_turn|end_of_turn)\s*>(?:user|model|system)?[ \t]*\n?"
    r"|<\|\s*start_header_id\s*\|>[^<\n]{0,40}<\s*\|\s*end_header_id\s*\|>[ \t]*\n?"
    r"|</?s>"
    r"|\uFFFD"
    r"|[\u200B-\u200D\uFEFF]"
    r")",
    re.IGNORECASE,
)

# Reasoning envelopes: Gemma channels, <think> blocks and bracketed variants.
_REASONING_BLOCK_RES = (
    re.compile(r"<\|\s*channel\s*>\s*thought\b\s*([\s\S]*?)<\s*channel\s*\|>", re.IGNORECASE),
    re.compile(r"<\|\s*thought\s*>\s*([\s\S]*?)<\s*thought\s*\|>", re.IGNORECASE),
    re.compile(r"\[\|\s*thought\s*\|\]\s*([\s\S]*?)\[/\|\s*thought\s*\|\]", re.IGNORECASE),
    re.compile(r"<think>\s*([\s\S]*?)</think>", re.IGNORECASE),
)

# Reasoning opened but never closed (generation stopped by max_tokens).
_UNCLOSED_REASONING_RES = (
    re.compile(r"<\|\s*channel\s*>\s*thought\b\s*([\s\S]*)$", re.IGNORECASE),
    re.compile(r"<\|\s*thought\s*>\s*([\s\S]*)$", re.IGNORECASE),
    re.compile(r"<think>\s*([\s\S]*)$", re.IGNORECASE),
)

_OPEN_TOKENS = (
    "<|channel>thought",
    "<|thought>",
    "[|thought|]",
    "<think>",
)

_CLOSE_TOKENS = (
    "<channel|>",
    "<thought|>",
    "[/|thought|]",
    "</think>",
)

_STRIP_TOKENS = (
    "<|turn>assistant",
    "<|turn>model",
    "<|turn>user",
    "<|turn>system",
    "<|turn>",
    "<turn|>",
    "<start_of_turn>model",
    "<start_of_turn>user",
    "<start_of_turn>system",
    "<start_of_turn>",
    "<end_of_turn>",
    "<|im_start|>assistant",
    "<|im_start|>user",
    "<|im_start|>system",
    "<|im_start|>",
    "<|im_end|>",
    "<|eot_id|>",
    "<|endoftext|>",
    "<|begin_of_sentence|>",
    "<|end_of_sentence|>",
    "</s>",
    "<s>",
    "\uFFFD",
)

_ALL_LOOKAHEAD_PREFIXES = tuple(p.lower() for p in (_OPEN_TOKENS + _CLOSE_TOKENS + _STRIP_TOKENS))


def strip_model_artifacts(text: str) -> str:
    """Remove leaked tokenizer control tokens."""
    if not text:
        return ""
    out = _CONTROL_TOKEN_RE.sub("", text)
    return out.lstrip("\r\n")


def extract_reasoning_and_content(text: str) -> Tuple[str, str]:
    """Split reasoning blocks (Gemma channels, <think>) from the visible reply. Returns (content, reasoning)."""
    if not text:
        return ("", "")

    reasoning_parts = []
    work = text

    for pattern in _REASONING_BLOCK_RES:
        def _collect(match):
            chunk = match.group(1).strip()
            if chunk:
                reasoning_parts.append(chunk)
            return ""
        work = pattern.sub(_collect, work)

    for pattern in _UNCLOSED_REASONING_RES:
        match = pattern.search(work)
        if match:
            chunk = match.group(1).strip()
            if chunk:
                reasoning_parts.append(chunk)
            work = work[:match.start()]

    cleaned = strip_model_artifacts(work).strip()
    reasoning = strip_model_artifacts("\n\n".join(reasoning_parts)).strip()
    return (cleaned, reasoning)


class StreamSanitizer:
    """Incremental sanitizer: routes reasoning deltas and strips control tokens split across chunks."""

    def __init__(self) -> None:
        self._buf = ""
        self._in_reasoning = False
        self._seen_content = False

    def feed(self, chunk: str) -> Tuple[str, str]:
        """Consume a raw text delta and return (content_delta, reasoning_delta)."""
        if not chunk:
            return ("", "")

        self._buf += chunk
        content_out: list = []
        reasoning_out: list = []

        while self._buf:
            lower = self._buf.lower()

            lt_idx = self._buf.find("<")
            br_idx = self._buf.find("[")
            uff_idx = self._buf.find("\uFFFD")
            candidates = [i for i in (lt_idx, br_idx, uff_idx) if i != -1]
            if not candidates:
                self._emit(self._buf, content_out, reasoning_out)
                self._buf = ""
                break

            idx = min(candidates)
            if idx > 0:
                self._emit(self._buf[:idx], content_out, reasoning_out)
                self._buf = self._buf[idx:]
                continue

            # The buffer may still grow into a longer known token: wait for more input.
            if self._has_longer_prefix(lower):
                break

            matched_len = self._try_consume_exact(lower)
            if matched_len > 0:
                self._buf = self._buf[matched_len:]
                continue

            # Ordinary character ('<' or '[' in prose, JSON arrays, etc.).
            self._emit(self._buf[0], content_out, reasoning_out)
            self._buf = self._buf[1:]

        return ("".join(content_out), "".join(reasoning_out))

    def finish(self) -> Tuple[str, str]:
        """Flush any buffered tail at end of stream."""
        if not self._buf:
            return ("", "")
        tail = strip_model_artifacts(self._buf)
        self._buf = ""
        if self._in_reasoning:
            return ("", tail)
        return (tail, "")

    def _emit(self, text: str, content_out: list, reasoning_out: list) -> None:
        clean = text.replace("\u200b", "").replace("\u200c", "").replace("\u200d", "").replace("\ufeff", "")
        if not clean:
            return
        if self._in_reasoning:
            reasoning_out.append(clean)
        else:
            if not self._seen_content:
                clean = clean.lstrip("\r\n")
                if not clean:
                    return
                self._seen_content = True
            content_out.append(clean)

    def _try_consume_exact(self, lower: str) -> int:
        if not self._in_reasoning:
            for tok in _OPEN_TOKENS:
                if lower.startswith(tok):
                    self._in_reasoning = True
                    return self._skip_one_newline(lower, len(tok))
        else:
            for tok in _CLOSE_TOKENS:
                if lower.startswith(tok):
                    self._in_reasoning = False
                    return self._skip_one_newline(lower, len(tok))

        for tok in _STRIP_TOKENS:
            if lower.startswith(tok):
                pos = len(tok)
                if pos < len(lower) and lower[pos] == "\n":
                    pos += 1
                return pos

        if lower.startswith("<|start_header_id|>"):
            end = lower.find("<|end_header_id|>")
            if end != -1:
                pos = end + len("<|end_header_id|>")
                if pos < len(lower) and lower[pos] == "\n":
                    pos += 1
                return pos

        return 0

    @staticmethod
    def _skip_one_newline(lower: str, pos: int) -> int:
        while pos < len(lower) and lower[pos] in (" ", "\t", "\r", "\n"):
            if lower[pos] == "\n":
                return pos + 1
            pos += 1
        return pos

    def _has_longer_prefix(self, lower: str) -> bool:
        if lower.startswith("<|start_header_id|>") and "<|end_header_id|>" not in lower and len(lower) < 64:
            return True
        return any(target.startswith(lower) and len(target) > len(lower) for target in _ALL_LOOKAHEAD_PREFIXES)


# Where a small model starts writing the next chat turn itself ("USER: ...", "Human: ...").
# Uppercase labels are cut anywhere (they follow the answer directly: '...}USER: ...'),
# mixed-case ones only at the start of a line so ordinary prose is left alone.
_ROLE_LEAK_RE = re.compile(
    r"(?:USER|HUMAN|ASSISTANT|SYSTEM)[ \t]*:"
    r"|(?:^|\n)[ \t]*(?:User|Human|Assistant|System|### ?(?:User|Instruction|Response))"
    r"[ \t]*(?:\([^)\n]{0,40}\))?[ \t]*:",
)


def cut_role_leak(text: str) -> str:
    """Drop everything from the first invented chat turn on (the model talking for the user)."""
    if not text:
        return ""
    match = _ROLE_LEAK_RE.search(text)
    if not match:
        return text
    return text[: match.start()].rstrip()


class JsonEndDetector:
    """Finds where the first complete top-level JSON value ends in a growing text.

    Used to stop generation as soon as the JSON a client asked for is complete, so small models
    cannot append an invented dialogue ("USER: ...") or a second answer after it, and no tokens
    are wasted on that tail.
    """

    def __init__(self) -> None:
        self.depth = 0
        self.started = False
        self.in_string = False
        self.escape = False
        self.done = False
        self.consumed = 0

    def feed(self, text: str) -> int:
        """Consume more content; returns -1 while incomplete, else the index in [text] right after the JSON end."""
        if self.done:
            return 0
        for i, ch in enumerate(text):
            self.consumed += 1
            if not self.started:
                if ch in "{[":
                    self.started = True
                    self.depth = 1
                continue
            if self.in_string:
                if self.escape:
                    self.escape = False
                elif ch == "\\":
                    self.escape = True
                elif ch == '"':
                    self.in_string = False
                continue
            if ch == '"':
                self.in_string = True
            elif ch in "{[":
                self.depth += 1
            elif ch in "}]":
                self.depth -= 1
                if self.depth == 0:
                    self.done = True
                    return i + 1
        return -1
