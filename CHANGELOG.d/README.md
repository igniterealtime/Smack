# Changelog Fragments

Every change that belongs in the changelog gets its own file in this directory.
When a release is made, [towncrier](https://towncrier.readthedocs.io) collects these files into `CHANGELOG.md` and removes them.

Name the file `<issue>.<type>.md`, for example `SMACK-938.bugfix.md`, or `+<name>.<type>.md` if there is no Jira issue for the change, for example `+minidns-2.task.md`.
The types are:

| Type          | Section in the changelog             |
|---------------|--------------------------------------|
| `summary`     | Paragraphs below the release heading |
| `breaking`    | Breaking Change                      |
| `security`    | Security                             |
| `feature`     | New Feature                          |
| `improvement` | Improvement                          |
| `bugfix`      | Bug                                  |
| `task`        | Task                                 |

The file contains the entry as it should appear in the changelog, written in Markdown for the *users* of Smack.
Do not add the leading `- ` nor the link to the issue, both are added by towncrier:

```
Busy loop in SmackReactor
```

If a change resolves several issues, then create a file with the same content for each of them, and towncrier will merge them into a single entry.
A second entry for the same issue and type takes a counter, for example `SMACK-938.bugfix.1.md`.

## Stable Branches

The stable branch, for example `4.5`, is regularly merged into `master`, and so are its changelog fragments.
Therefore, add the fragment on the oldest branch that gets the change.

Merge the stable branch into `master` before *and* after making a release from it.
The merge after the release removes the released fragments from `master`.
But if a change was cherry-picked from `master` to the stable branch, then this only works if there was also a merge between the cherry-pick and the release.
Otherwise the fragment stays in `master`, and the change is listed again in the next release made from there.

If both branches added a release to `CHANGELOG.md`, then the merge causes a conflict, which is resolved by keeping both releases.

## Cheat Sheet

```bash
towncrier create --edit SMACK-938.bugfix.md    # new fragment
towncrier create --edit +minidns-2.task.md     # new fragment without an issue
towncrier build --draft --version 4.5.1        # preview the changelog of the next release
towncrier build --yes --version 4.5.1          # update CHANGELOG.md and 'git rm' the fragments
```
