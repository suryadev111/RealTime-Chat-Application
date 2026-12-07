# Chat Protocol Specification

Line-based TCP protocol (`UTF-8`, newline-terminated, `|`-delimited). Newlines and backslashes inside message text are escaped (`\\` and `\n`).

## Client to Server

| Command | Format | Description |
| --- | --- | --- |
| `REGISTER` | `REGISTER\|user\|pass` | Create an account |
| `LOGIN` | `LOGIN\|user\|pass` | Authenticate; must be sent before chat commands |
| `MSG` | `MSG\|toUser\|text` | Send a one-on-one message |
| `GROUP_CREATE` | `GROUP_CREATE\|name` | Create a group (creator auto-joins) |
| `GROUP_JOIN` | `GROUP_JOIN\|name` | Join an existing group |
| `GROUP_LEAVE` | `GROUP_LEAVE\|name` | Leave a group |
| `GROUP_MSG` | `GROUP_MSG\|name\|text` | Send a message to a group |
| `HISTORY` | `HISTORY\|withUserOrGroup\|limit` | Fetch recent history (`1`–`100`) |
| `USERS` | `USERS` | List currently online users |
| `ALL_USERS` | `ALL_USERS` | List all registered users except self |
| `GROUPS` | `GROUPS` | List groups the logged-in user belongs to |
| `LOGOUT` | `LOGOUT` | Disconnect cleanly |

## Server to Client

| Response | Format | Meaning |
| --- | --- | --- |
| `OK` | `OK\|message` | Command succeeded |
| `ERROR` | `ERROR\|reason` | Command failed |
| `MSG` | `MSG\|fromUser\|text\|timestamp` | Incoming one-on-one message |
| `GROUP_MSG` | `GROUP_MSG\|group\|fromUser\|text\|timestamp` | Incoming group message |
| `STATUS` | `STATUS\|user\|ONLINE` or `OFFLINE` | Presence change |
| `USERS` | `USERS\|user1,user2,...` | Online user list (`USERS\|` if empty) |
| `ALL_USERS` | `ALL_USERS\|user1,user2,...` | All registered users except self (`ALL_USERS\|` if empty) |
| `GROUPS` | `GROUPS\|group1,group2,...` | User's joined groups (`GROUPS\|` if empty) |
| `HISTORY` | `HISTORY\|sender\|text\|timestamp` | One line per history entry, followed by `OK\|History complete (n)` |
