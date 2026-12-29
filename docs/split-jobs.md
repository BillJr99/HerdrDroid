# Split a job between three agents

A new task stays whole unless you choose to split it. In **＋ New task**, choose a server with a board, a Git folder and a goal. Use **Split into three parts** to fill in the assignments yourself.

If an agent suggests a split, paste its suggestion into **Agent proposal** and choose **Review split**. Use three lines. Each line gives a title, an agent, paths relative to the repository, a deliverable and a check. Separate paths with commas. For example, a search filter might need these three pieces of work.

```text
Implement the filter | codex | search/,query/ | Filter branch | A blank search shows every result
Prepare examples | pi | fixtures/ | Sample inputs and expected outputs | Include empty and nonempty queries
Plan accessibility checks | omp | docs/ | Test plan | Each step lists an expected result
```

Choose three different installed agents. Each agent needs separate files and must be able to start without another agent's changes. Keep private information off the shared board. **Keep as one job** discards the split and keeps the goal.

Confirm independence and choose **Review split**. Check the agents, paths, branches, tab labels, cards and exact messages. Each part gets a branch from the reviewed commit. Uncommitted changes stay in the original folder. Only **Start three parts** authorizes the work. A suggestion, timer or automatic answer cannot start it.

The phone records progress before each step. If a step fails, later steps stop. The app leaves existing copies, tabs and cards in place. Open **＋ New task** on the same server and use **Check** beside the job identifier to see saved progress, linked card status and the latest note. A message marked **May have happened** needs a check in the conversation before you resend anything. Opening the report sends nothing.

Look in **Waiting on you** for questions. Review and combine the branches yourself, then run the checks on the combined result. A completed card says only that its part is done.

DSH Go inspired the idea of splitting a job.
