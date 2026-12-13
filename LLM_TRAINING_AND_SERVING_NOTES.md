# How chat LLMs are trained and served — conversation notes

> **Search terms to find this again:**
> **pre-training vs fine-tuning** · **SFT** · **RLHF** · **InstructGPT** · **PPO clipped objective** · **reward model** · **KL penalty** · **DPO** · **GRPO** · **chat template** · **ChatML `<|im_start|>`** · **special tokens** · **loss masking** · **end-of-turn token / how the model stops** · **KV cache** · **inference engine vs API vs client** · **llama.cpp vs Llama vs Ollama** · **GGUF** · **quantization**
>
> Conversation date: 2026-12-13 (Claude Code session in `jvm-troubleshooting-agentic-assistant`, started from a video about early GPT pre-training).

---

## 1. How the "next-word predictor" became an assistant

There aren't two models joined together. It's **one network, trained further**. Post-training continues from the pre-trained weights.

The InstructGPT recipe (OpenAI, 2022, which led to ChatGPT):

1. **Pre-training:** predict the next token over trillions of tokens of internet text. This gives knowledge, but the model only *continues documents*.
2. **Supervised fine-tuning (SFT):** the same next-token objective on tens of thousands of human-written prompt → ideal-reply conversations. It teaches the format and the role ("I'm the helpful one").
3. **RLHF:** humans rank several answers, a **reward model** learns those rankings, and then the language model is tuned with RL (PPO) to score well. The reward model is thrown away afterwards.

Rule of thumb: *pre-training gives capability and knowledge; post-training gives format and personality.*

## 2. Chat templates (`<|user|> … <|assistant|>`)

- A transformer sees **one flat token sequence**, so a conversation is flattened with role markers.
- ChatML example:
  ```
  <|im_start|>system
  You are a helpful assistant.<|im_end|>
  <|im_start|>user
  What's the capital of France?<|im_end|>
  <|im_start|>assistant
  Paris.<|im_end|>
  ```
  Llama 3 uses `<|start_header_id|>role<|end_header_id|> … <|eot_id|>`. Each family has its own template, and the wrong one hurts quality. In Hugging Face: `tokenizer.apply_chat_template()`.
- Markers are **special tokens**: single token IDs whose meaning is learned in fine-tuning. User-typed `<|im_start|>` text is tokenized as ordinary characters, which gives a partial defence against faking roles.
- **Training:** the model sees the whole conversation, but the **loss is counted only on assistant tokens**. That governs *what it's graded on*, not *what it can see*.
- **Inference:** the app formats the conversation, adds an open `<|im_start|>assistant\n`, and the model just continues from there.

### Common misconception (corrected)
The model does **not** look only at your last message. It reads the **entire conversation every turn** (system prompt, all earlier turns, its own replies) through attention. The markup **labels roles**. It doesn't hide context. The model is **stateless**: the client resends the whole transcript each turn, which is why context limits and summarising exist. A **KV cache** saves recomputing earlier tokens, but logically it's the same as rereading everything.

What the markup does:
- separates **all roles**: system, user, assistant (its own words), tool results
- tells the model *whose turn it is*, so it doesn't continue writing your message
- separates trust levels (system rules vs. user requests vs. tool data)

## 3. How the model knows when to stop

- Every assistant reply in the training data ends with an **end-of-turn token** (`<|im_end|>`, `<|eot_id|>`), and the model is graded on predicting it.
- At inference, the end token's probability rises once the answer reads as complete, and it gets sampled.
- **The surrounding code** watches for that token ID and stops. The model just predicts "end" as one more token.
- Backstops: **`max_tokens`** (stop reason `max_tokens` vs `end_turn`), **stop sequences**, and **tool calls**, which pause generation while the app runs the tool.

## 4. PPO (Proximal Policy Optimization)

A general RL algorithm (Schulman et al., 2017), reused for RLHF.

| RL term | In RLHF |
|---|---|
| Policy | the LLM being trained |
| Action | the next token |
| Episode | one full response |
| Reward | the reward model's score at the end |

**Four models in memory:** the policy, a frozen **reference** (SFT) copy, the **reward model**, and a **value model (critic)**.

Each step: generate → score → subtract the **KL penalty** → compute per-token **advantages** (did better or worse than the critic expected; GAE) → update with clipping.

- Reward with KL penalty: `R = RM(prompt, response) − β · log(π_policy / π_ref)`. This prevents **reward hacking** and drift from normal language.
- **Clipped objective:** `r = π_new / π_old`, `L = min(r·A, clip(r, 1−ε, 1+ε)·A)`, `ε ≈ 0.2`. It caps how far each update moves, keeps training stable, and allows several passes over the same costly batch.

Successors:
- **DPO** (2023): no reward model and no RL loop; trains directly on preferred/rejected answer pairs.
- **GRPO** (DeepSeek, 2024): no critic; the baseline is the average score of a group of answers to the same prompt. Popular for reasoning models with checkable rewards (maths answers, code tests).

## 5. What "the app" is: the layers around the model

The model is only a function: **tokens in → probabilities for the next token**. Everything else is ordinary code:

1. **Inference engine** (vLLM, TensorRT-LLM, llama.cpp): tokenizes, runs the model, **samples** (temperature, top-p), checks stop conditions, manages the KV cache, batches users.
2. **API server** (Anthropic/OpenAI APIs): applies the **chat template**, returns text, tool calls and a stop reason; handles auth, rate limits and billing.
3. **Client application** (ChatGPT, the Claude app, Claude Code, **jtroubleshoot**): stores and **resends the history**, displays output, **runs tools** and loops (that loop is the "agent"), and trims or summarises long history.

jtroubleshoot is a layer-3 client.

## 6. Llama vs llama.cpp vs Ollama

| Name | What it is | Layer |
|---|---|---|
| **Llama** | Meta's model family: the **weights** (2023→) | the model |
| **llama.cpp** | Georgi Gerganov's C/C++ engine (March 2023) that ran LLaMA on a laptop. Now runs many models (Mistral, Qwen, Gemma, DeepSeek…). The name is historical. Includes `llama-server`. | 1 (engine) |
| **Ollama** | A Go tool, like "Docker for local models": `ollama pull/run`, a local API on **port 11434** (OpenAI-compatible), a **Modelfile**, and **loads/unloads multiple models on demand**. Historically built on llama.cpp; since 2025 it has been moving some models to its own engine on the shared `ggml` library. | 1 + 2 locally |

Key enablers from llama.cpp:
- **Quantization:** 4–5 bits per weight instead of 16, so a 7B model shrinks from about 14 GB to about 4 GB.
- **GGUF:** a single file holding the quantized weights plus metadata (tokenizer and chat template).

```
Your app (jtroubleshoot)          ← client
      │ HTTP
Ollama                            ← API, templates, model loading
      │
llama.cpp / ggml engine           ← tokenize, run, sample, stop
      │
GGUF file (Llama / Qwen / Mistral weights)
```
