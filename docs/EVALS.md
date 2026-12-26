# Evals: how good is the task model?

The emulator tests in `ci.yml` check the app with a fake task model. The evals let the **real** one do
22 phone tasks and count how many work. They answer questions such as "did the new prompt help?" and
"is another model better?".

## Set up once

1. On GitHub, open Settings › Environments, create the environment `evals`, and under "Deployment branches
   and tags" allow only `main`.
2. Add your OpenCode Go key there as the environment secret `OPENCODE_API_KEY`.

Never put the key into a file, a pull request or a chat.

## Run

- By hand: Actions › Evals › Run workflow. You can choose the number of trials, the tasks and the model.
- By itself: every night, but only if `main` changed since the last successful run.

Three trials of all tasks are about 66 tasks. The relay refuses more than 1500 requests in one run, so a
mistake cannot use up the plan. The report says how many requests and tokens were used. The report is on
the page of the run; `eval-results` has every request, the answers, and a picture for each failed trial.
This repository is public, so these files are too. They contain only the made-up data of the practice apps.

## How it works

- The model operates four practice apps (Reef Notes, Chat, Shop and Options), and Android's Contacts and
  Clock. A simulated user presses Allow or Don't allow and answers questions.
- **The score comes from the phone's state after the task**, not from what the model says. Everything that
  changed but should not have is a mistake too, such as a second message. Some tasks are right only if the
  model asks first, or says that it could not be done.
- Every trial starts with the same data. The practice apps are not part of the app that users get.
- `tools/evals/relay.py` on the GitHub computer adds the key to each request. The app in the emulator has a
  made-up key, so the real one cannot end up in its log or in the results.
- A task that goes wrong does not make the run fail. The run fails if the setup is broken, or if the
  provider did not answer in more than 10 % of the trials. Those trials are not counted.

## Read the numbers with care

With 66 trials the true rate can be about 10 points higher or lower than the measured one. Trials of the
same task are alike, so the real uncertainty is larger still. Before you believe a small difference, run
more trials. Read the failed trials as well: sometimes the task or the app is at fault, not the model.

The evals do not cover voice, Gemini, real accounts, or phones of other makers.

## Add a task

Add an `EvalTask` to `EvalTasks.kt` with a goal, the wanted change and a scripted solution.
`EvalReferenceTest` runs on every pull request, without a key, and checks that the solution passes and that
doing nothing does not. If you change the goal of a task, give it a new id, because its old results no
longer compare.
