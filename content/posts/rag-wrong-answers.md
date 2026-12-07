---
title: RAG wrong answers: why retrieval fails and how to fix it
date: 2026-12-07
description: Why a chatbot over your documents gives confident wrong answers, how bad chunks and missed retrieval cause it, and how to measure and fix each part.
tags: LLM, RAG
---

## The question

You build a chatbot over your company's documents. In the demo, it answers a dozen questions perfectly. In production, users report that it quotes an old policy, mixes up two products, misses a document that clearly has the answer, and states all of it with complete confidence.

The model is a good one. Swapping it for a bigger model barely helps.

> The answer is in our documents. Why does the AI get it wrong?

Usually the model never **saw** the right text. It answered from whatever the search step handed it, and that search step went wrong.

> [!SUMMARY]
> By the end you will know:
>
> 1. How **RAG** works, and why the model can only be as good as the text it is given
> 2. Common failures: bad text and chunks, missed retrieval, stale indexes, wrong context size and no "I don't know"
> 3. How to **diagnose** by measuring retrieval separately from the answer
> 4. How to fix each, and where fixes backfire

## First, what RAG is

A **language model** is a program that predicts text, and chat assistants are built on one. It learned from public text, so it has never read your private documents. You cannot paste them all in either. A model reads only a limited amount of text per question, and every extra word costs money and time.

So the trick is to hand it only the few pages that matter for this one question. **Retrieval-augmented generation (RAG)** does that. Think of an open-book exam where a librarian fetches the pages and you answer from them. Where it stops: if the librarian fetches the wrong pages, you still write a confident answer.

The hard part is finding the right pages quickly. Searching for the exact words of the question fails, because people and documents word things differently ("money back" and "refund"). So RAG searches by **meaning**, and that needs three steps:

1. **Prepare (once):** split each document into pieces called **chunks** (a whole manual is too big to hand over, and one page is more likely to match one question). Turn each chunk into an **embedding**: a list of numbers that works like map coordinates. A model trained on huge amounts of text places chunks with similar meanings close together, as a map puts nearby towns close. Store them in an **index**, a store you can search by closeness (often called a vector database).
2. **Retrieve (per question):** embed the question the same way, and find the chunks whose embeddings are closest. Because the question and the chunks sit on the same map, "money back" lands near "refund". The index returns the top few (this is **top-k**, where k is how many you keep), which is a quick guess at the best matches, not a guarantee.
3. **Generate:** paste those chunks into the **prompt** (the text you send the model) and ask it to answer **using them**.

```pseudocode
chunks = search(embed(question), top = 5)     # the 5 closest chunks
prompt = "Answer using only this text:\n" + chunks + "\n\nQuestion: " + question
answer = model(prompt)
```

Everything depends on step 2. The model cannot check the chunks against the real documents. It only continues the text in front of it, so if the right chunk is missing, it still writes a fluent answer.

```diagram
type: flow
alt: A question is embedded, the closest chunks are found in the index, pasted into the prompt, and the model answers from them.
caption: Figure 1. The model only sees what search hands it. A bad search gives a confident wrong answer.
Question is embedded -> Search the index for chunks -> Wrong chunks come back -> Model answers confidently !
```

## The failures

**1. Bad text extraction.** Before chunking, the document is turned into plain text. PDFs and web pages often come out as garbage: headers and footers repeated on every page, tables flattened into a jumble, scanned pages with no text at all, menus and cookie banners mixed in. The embedding model turns whatever text it receives into numbers, and it cannot tell junk from content. A chunk of "Page 3 of 40 | Confidential" gets a place on the map like any other, and it can crowd out a real answer.

**2. Chunks that cut the meaning.** A document is split into pieces of, say, 500 words, because the split has to happen somewhere and a cut does not respect sentences. A refund policy says "Refunds are available within 30 days" in one chunk, and "except for opened software" in the next. The retrieved chunk is true and incomplete. A table split in half, or a chunk that lost its heading ("30 days" for *which* product?), does the same.

Chunk size is a trade-off. A small chunk has one clear meaning but loses its context. A big chunk keeps the context but mixes several topics, so its place on the map is a blur. No size suits every document.

**3. Retrieval that misses.** Embeddings find text about the same **topic**, not necessarily the right answer. The map only records "what is this about", so a 2023 policy and a 2025 policy sit almost on top of each other, and the old one can win. Embeddings squeeze a whole chunk into one list of numbers, so exact details are the first thing lost: error codes (`E-4012`), product IDs and names, which people search for constantly. In a chat, a follow-up like "what about the EU?" means nothing when embedded alone, because the topic is in the earlier messages, not in those four words.

**4. An out-of-date or leaky index.** The index is a **copy** made at preparation time. It does not watch the documents. When a document changes, the index still holds last quarter's chunks, so the bot answers from old text. Deleted documents stay answerable. Worse, the search compares only meaning, and it knows nothing about who is asking. If all chunks are searchable by everyone, a user can get an answer built from a document they should not see. This is the access control problem (who may see what) again, in a new place.

**5. The wrong amount of context.** Too few chunks and the answer may not be among them. Too many and the answer is buried among distractions, and the model can follow an irrelevant passage instead. In a 2023 study of the models of that time, information in the middle of a long prompt was used worse than at the start or end. Newer models may behave differently. Every chunk also costs tokens on every call (see [the cost post](/posts/llm-token-cost/)).

**6. No way to say "I don't know".** A model is trained to continue text, and an answer is always a likely continuation. Nothing in a plain RAG pipeline checks whether the retrieved text actually contains the answer. Search always returns the closest chunks, even when the closest is still far away. So when the retrieved text is irrelevant, the model answers anyway, and neither it nor the user is told that the search found nothing good.

## How to diagnose it

The key is to stop judging only the final answer. A wrong answer has two possible causes that need opposite fixes: the search did not find the right text, or the model had it and used it badly. If you only read the answer, you cannot tell which, and you may spend weeks changing prompts when the search was the problem. **Split the problem in two:** did retrieval find the right text, and did the model use it well?

**1. Log everything.** For each question, store the question, the chunks retrieved with their scores, the final prompt, and the answer. Without this, you are guessing.

**2. Read the chunks.** Print 20 random chunks and read them. If a chunk is unreadable to you, it is unreadable to the search.

**3. Build a small test set.** Collect 30 to 50 real questions, each with the document (or section) that should answer it. Without it, every change is judged by trying a few questions by hand, and you cannot tell whether a fix helped or just moved the failure. It takes an afternoon and pays back every week.

**4. Measure retrieval alone.** For each test question, check whether the correct document appears in the top results. This is called **recall at k** (here k is 5, the number of results you keep):

```pseudocode
hits = 0
for each (question, correctDoc) in testSet:
    results = search(embed(question), top = 5)
    if correctDoc in documentsOf(results):  hits += 1
recall_at_5 = hits / testSet.size
```

**5. Read the failures one by one.** If the right chunk was **not** retrieved, it is a search problem (text extraction, chunking, keywords, filters). If it **was** retrieved and the answer is still wrong, it is a prompt or model problem. This one split tells you where to spend your effort.

### See it yourself

[RagDemo.java](/code/rag-wrong-answers/RagDemo.java) shows three of these failures in a few lines. It uses plain word matching, not embeddings, so it needs no libraries. The failures are the same kind. This is real output from Java 21:

```text
Demo 1: chunks of 6 words
  chunk 1: Refunds are available within 30 days
  chunk 2: of purchase, except for opened software.
  If only chunk 1 is retrieved, the exception is lost.

Demo 2: does the right chunk come first?
  questions copied from the documents: 4 of 4
  questions in the users' own words:   1 of 4

Demo 3: sent chunks 1 to 5, the answer cites 3 and 7
  [3] ok
  [7] NOT SENT: reject the answer
```

Demo 1 cuts the refund policy so that the exception lands in the next chunk. Demos 2 and 3 are the second and third pitfalls below. The full output is in [output-java21.txt](/code/rag-wrong-answers/output-java21.txt).

## Fix 1: clean the text, then chunk by meaning

Everything later in the pipeline works on the text you give it, so fix the text first. Use a parser that understands layout, run OCR (text recognition) on scanned pages, and strip repeated headers, footers and menus.

Then split on the document's own structure, such as headings and sections, not at a fixed length. The author already grouped related sentences under a heading, so a cut at a heading rarely separates an exception from its rule. Add a small **overlap** between chunks, so a sentence near a cut appears in both. Keep tables whole. Embedding models accept only a limited length of text, so check your model's limit.

Store the **title and heading path** with each chunk, and include them in the text you embed, so "30 days" arrives with "Software licenses > Refunds".

## Fix 2: search by keywords as well as meaning

Meaning search is good at paraphrase and weak at exact strings. Keyword search is the opposite. So use both. **Semantic search** is the embedding search above. **Keyword search** (such as BM25) scores exact word matches and favors rare words, which is why `E-4012` finds the one page that has it. Together they are called **hybrid search**. The two lists have scores on different scales, so merge them by rank and not by adding scores.

Check that the keyword search keeps codes such as `E-4012` whole. Many tokenizers (the step that splits text into words) break text at hyphens.

Then **rerank**. The first search is fast but rough, because it compares each chunk to the question separately, as a number on a map. A **reranker** is a model that reads the question and one chunk together, so it is far more accurate, but too slow to run on every chunk.

So **retrieve wide, keep narrow.** Fetch the top 30 to 50 chunks with the fast search, rerank them, and send only the best 3 to 5 to the model, with the strongest first (or at the start and end). This also fixes the wrong amount of context.

Use **metadata filters** (labels stored with each chunk) to narrow the search before it starts: product, region, document version, date. The map cannot tell a 2023 policy from a 2025 one, but a label can. Asking for "the current EU policy" should never compete with the 2023 US one.

For chat, **rewrite the question** into a standalone one using the conversation, so "what about the EU?" becomes "What is the refund policy for the EU?" before searching.

## Fix 3: keep the index current and respect permissions

The index is a copy, so re-index a document whenever it changes, and **remove** its chunks when it is deleted. Store who may read each document, and **filter the search by the asking user's permissions**. Do it before the model, not after: once a chunk is in the prompt, the model can quote it, and you cannot reliably take it back.

## Fix 4: let it say "not found"

The model will not decide to stay silent, so the pipeline has to. Set a minimum relevance score. If nothing passes, return "I could not find this in the documents" instead of generating. Scores are not comparable across models or question types, so tune the threshold on your own test set. Too strict, and the bot refuses questions it could have answered. Too loose, and it answers from weak matches.

In the prompt, ask for **citations** (see pitfall 3), and tell the model to answer "not found" when the text does not contain the answer.

## When the fix goes wrong

Three pitfalls look fine while they hurt you.

**1. Changing the embedding model.** Search works by comparing the numbers of the question with the numbers of each chunk. A better embedding model comes out, and you start using it, maybe only for new documents.

The trouble is that each model builds its own number space. Position 7 in one model's list means something different from position 7 in another's, so numbers from two models cannot be compared. If the lists differ in length, the comparison cannot run. If they match in length, it runs and quietly returns bad matches, with no error. A mixed index is just as bad: a question embedded with model B only compares sensibly with the chunks that model B made.

Instead, build a second index, re-embed **every** chunk with the new model, and run your test set on it. Switch over only if it scores better, then delete the old index. Store the model name next to the vectors, so you always know which is which.

**2. A test set that is too easy.** You wrote 50 test questions by taking a sentence from each document and turning it into a question. The document says "The refund window for annual plans is 30 days", and your question is "What is the refund window for annual plans?" Both share the same words, so almost any search finds it. You score 50 out of 50 and ship.

Real users write "can I get my money back after a year?" There is no shared wording. In the demo above, copied questions found the right chunk 4 times out of 4, and questions in the users' own words only once in 4. The perfect score told you nothing.

Build the test set from real logs and support tickets, in the users' own words, and note which chunk holds each answer.

**3. Invented citations.** You ask the model to cite its sources, and answers now arrive with "[3]" at the end. That looks trustworthy. But a model can cite a source that was never in the prompt, or attach a real source to a claim it does not support. Say you sent chunks 1 to 5 and the answer cites [7].

Check in code that every cited chunk was really among those you sent, as demo 3 does. Reject the answer, or retry, if not. This catches made-up sources only. It does not prove a source supports the claim, so show the cited passage next to the answer and let the reader check.

## Which should you use?

| Situation | Reach for |
|---|---|
| Answers are garbled or full of page headers | **Clean text extraction** (layout-aware parser, OCR) |
| Answers cut off mid-policy | **Structure-aware chunks** with overlap and headings kept |
| Exact terms, codes and names are missed | **Hybrid search** (keywords plus embeddings) |
| The right chunk is found but the answer ignores it | **Fewer, reranked chunks,** best first |
| Follow-up questions fail in chat | **Rewrite the question** as a standalone one |
| Old and new versions compete | **Metadata filters** by version, region and date |
| Different users may see different documents | **Permission filter** in the search itself |
| Confident answers to unanswerable questions | **A relevance threshold,** citations and a "not found" answer |
| You cannot tell what is failing | **A test set and recall at k,** measured before and after each change |

If you are not sure where to start, build the test set. Every improvement after that is a measurement instead of an opinion.

## The takeaway

1. RAG is **search first, then a model**. If search returns the wrong text, the model answers confidently from it.
2. The common failures are **bad text, bad chunking, missed retrieval, out-of-date or leaky indexes, wrong context size and no "not found"**.
3. Diagnose by **logging and reading retrieved chunks** and measuring **recall at k** on a test set, separately from answer quality.
4. Fix retrieval with clean text, structure-aware chunks, **hybrid search**, **reranking** and **metadata filters**.
5. Keep the index **fresh** and **permission-aware**, and let the system say "I could not find that".
