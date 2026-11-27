# How I connected Muse to my OpenMausBot crew

*Jack Kaiser · November 27, 2026*

## TL;DR

Muse, my personal assistant, can now send work to Professor X, the Chief of Staff bot on my Ubuntu workstation. Professor X can hand work to specialists and return one consolidated result. Muse uses the official OpenMausBot CLI over a private Tailscale connection. If a bot needs my input, Muse can bring the question or approval back to me and then pick up the same job.

## Why I built it

I wanted one place to ask for something, even when the work belongs with a specialist. I can ask Muse in the same conversation where I’m already working. Professor X knows the crew and decides who should handle each part. I get the result back through Muse and can still step in when there’s a decision to make.

## Architecture

```mermaid
flowchart LR
    Jack["Jack"] <-->|"Task, result, or question"| Muse["Geralt · Muse VM"]
    Muse <-->|"omb wraps the official CLI"| Tunnel["Tunnel proxy"]
    Tunnel <-->|"Tailscale · private tailnet"| Server["OpenMausBot on Ubuntu"]
    Server <--> PX["Professor X · Chief of Staff"]
    PX <-->|"Delegated work and results"| Crew["Specialist bots"]
```

Professor X is the single OpenMausBot contact in this setup. The roster below comes from his handshake reply and the team roles. For live availability in your own workspace, use `openmausbot status`. The table shows who Professor X can reach. Availability changes as bots take on work.

| Area | Bots |
| --- | --- |
| General assistance, routines and intelligence | Cable, Silver Surfer, Research |
| Engineering and labs | Sr Dev, Jr Dev, Forge |
| Podcast, media and production | Dr Doom, Modok, Cyber Video Studio |
| Design and visual production | Vision, Canvas, Pixel |

## Prerequisites

- A running OpenMausBot workspace and a bot named `Professor X`, or the name of your own lead bot. Give the lead access to the specialists you want it to coordinate.
- A private Tailscale path from the machine running Muse to the OpenMausBot server. My Muse VM uses a tunnel proxy to reach it.
- Node.js and npm on the machine that will run `openmausbot`, plus access to the MausBot app or signed-in server page to approve pairing.

## 1. Prepare the OpenMausBot side

1. Keep your existing workspace running. Check that your lead bot can coordinate the team from inside OpenMausBot.
2. Make the server reachable over your tailnet. Restrict access to the devices or proxy that need it. If you use Tailscale Serve, keep it private. **Do not expose the OpenMausBot server port publicly**, including through router port forwarding or Tailscale Funnel. [Tailscale Serve documentation](https://tailscale.com/docs/features/tailscale-serve)
3. Keep the MausBot app or signed-in server page available for the pairing request. Professor X already had Chief of Staff instructions, so I didn’t add a prompt on the OpenMausBot side.

## 2. Pair Muse and check the connection

Run this where Muse executes commands. Replace `<your-server>.ts.net` with your private server hostname. If you use a VM proxy, verify that it can reach the private URL before pairing.

```sh
npm install -g openmausbot
openmausbot login "https://<your-server>.ts.net" --name muse
```

When MausBot shows **A terminal wants to control MausBot**, compare the code in the app with the one in the terminal. Press **Allow** if they match and you started the request. The CLI manages the sign-in, which lasts about 30 days and renews with use subject to the server’s limits. [OpenMausBot headless CLI guide](https://github.com/milind-soni/OpenMausBot/blob/main/docs/headless-cli.md#sign-in-once)

```mermaid
sequenceDiagram
    participant CLI as Muse terminal
    participant App as MausBot pairing card
    actor Owner as Workspace owner
    CLI->>App: Request sign-in
    App->>Owner: Show terminal request and short code
    Owner->>Owner: Compare codes privately
    Owner->>App: Press Allow
    App-->>CLI: Finish pairing
```

*Pairing illustration. I’ve omitted the one-time code and used a diagram for the card.*

```sh
openmausbot whoami
openmausbot status
```

Confirm that `whoami` points to the expected workspace and that `status` shows your lead bot. We then added a small Muse-side wrapper, `omb delegate "task"`, and a connector note that tells future Muse conversations when to use it, how to check the result, and when to bring a decision back to me. You can follow the rest of this guide with the official CLI alone.

## Copy-paste prompts

### What I asked Muse

```text
I want to start using you to communicate with my locally maintained OpenMausBot setup to be able to delegate tasks to my chief of staff bot called Professor X. That bot dishes out and delegates all tasks for bots in OpenMausBot. I want you to be able to get responses and have two-way communication. Look at the documentation for OpenMausBot, as there is a way to communicate via API to each MausBot bot.
```

### The handshake Geralt sent Professor X

```text
Connectivity test from Geralt, Jack's Muse assistant. This is a handshake, not a work order: reply briefly confirming you received this, state your role, and list which bots you can delegate to. Do not start any other work.
```

Save the handshake text to `handshake.txt` and send it with the CLI, or ask Muse to send the exact text to Professor X.

```sh
openmausbot run "Professor X" --message-file handshake.txt --json
```

**From the actual handshake conversation**

> **Professor X:** Received, Geralt. I’m Professor X, Jack’s Chief of Staff and single point of contact in OpenMausBot. I can delegate to Forge, Silver Surfer, Dr Doom, Cable, Sr Dev, Jr Dev, Modok, Research, Cyber Video Studio, Vision, Canvas, and Pixel.

The test confirmed that Professor X received the message and that a reply made it back. The message asked him to stop after confirming receipt, his role, and the roster.

### Optional instructions for your lead bot

```text
Geralt is my Muse assistant. For work I authorize through this connection, coordinate the relevant specialists and return one consolidated result. Bring any question or approval that needs my decision back through the job. Follow the workspace’s usual permissions and approval rules.
```

## How the two-way flow works

```sh
openmausbot run "Professor X" "<task>" --json
```

By default, `run` opens a conversation and waits for the lead and each delegated task that the job is tracking, including work delegated onward. `--json` puts one document on standard output with the job state, final reply, job tree and linked files. Progress goes to standard error. Check the job state and the tree if you need to know whether every part succeeded. `--strict` makes a teammate failure fail the run as well. [OpenMausBot CLI guide for run and wait](https://github.com/milind-soni/OpenMausBot/blob/main/docs/headless-cli.md#run-and-wait)

**Terminal illustration** · The two panes below show possible `state` values. This is a shortened example of the output, with private identifiers and the rest of the response omitted.

| Completed job | Human decision needed |
| --- | --- |
| `{"state":"completed"}` | `{"state":"needs-input"}` |
| Exit `0` | Exit `3` with the default input handling |

With exit `3`, Muse should bring the exact question or approval to me. I can then answer or approve in the original MausBot conversation. Once I’ve responded, Muse can reattach to the same job using the thread and job start time from the CLI output. A fresh `run` would launch another job.

```sh
openmausbot messages --thread "<thread-id>" --limit 30 --json
openmausbot wait --thread "<thread-id>" --since "<job-start-ms>" --json
```

Use `messages` to look at the conversation and `wait` to follow a job that’s already started. `send` delivers a message and returns immediately, which is useful when you only need to send a follow-up. [OpenMausBot CLI command reference](https://github.com/milind-soni/OpenMausBot/blob/main/docs/headless-cli.md#commands)

## A real delegation

After the handshake, I gave Muse a real assignment: ask Professor X to write this setup guide, document the prompts and the approval flow, and publish it to my GitHub. The work order landed in a separate Professor X conversation. Here’s the short version of what Muse sent, in a form you can adapt.

```sh
omb delegate "Write a GitHub guide to our Muse and OpenMausBot setup. Include both prompts, the approval flow, and redacted visuals."
```

*Conversation illustration · Condensed from the real work order. The handshake transcript above shows the actual bot reply.*

```mermaid
sequenceDiagram
    actor Jack
    participant Muse as Geralt in Muse
    participant PX as Professor X conversation
    Jack->>Muse: Ask for a GitHub setup guide
    Muse->>PX: Deliver the writing and publication work order
    Note over PX: Prepare guide with public-safe examples
```

## Limits worth knowing

- The handshake verified message delivery and a reply. The approval and reconnect examples show the documented CLI behavior.
- The workstation, Tailscale route and VM proxy need to be available for Muse to reach the server. If a run disconnects or times out, check the original job before sending the task again.
- Each bot still works with its own tools and approval rules. Pairing Muse authorizes the CLI connection. Actions that need human approval still need it.
- Keep the service on the tailnet and keep real hostnames, pairing codes, credentials, session IDs and raw job output out of public examples.
