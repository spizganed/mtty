import test from 'node:test';
import assert from 'node:assert/strict';
import { lastContext, estimate } from './chatsize.js';

test('claude: the usage of the last assistant message', () => {
  const tail = [
    '{"type":"assistant","message":{"usage":{"input_tokens":5,"cache_read_input_tokens":100,"cache_creation_input_tokens":10,"output_tokens":2}}}',
    '{"type":"assistant","message":{"usage":{"input_tokens":3,"cache_read_input_tokens":150000,"cache_creation_input_tokens":200,"output_tokens":800}}}',
    '{"type":"user","message":{"content":"next"}}',
  ].join('\n');
  assert.deepEqual(lastContext(tail), { tokens: 151003, window: null });
});

test('codex: the last token_count event with its window', () => {
  const tail = '{"type":"event_msg","payload":{"type":"token_count","info":{"model_context_window":272000,"last_token_usage":{"total_tokens":90000}}}}';
  assert.deepEqual(lastContext(tail), { tokens: 90000, window: 272000 });
});

test('a cut first line and no usage give null', () => {
  assert.equal(lastContext('usage":{"input_tok\n{"type":"user"}'), null);
});

test('the estimate', () => assert.equal(estimate(600000), 100000));
