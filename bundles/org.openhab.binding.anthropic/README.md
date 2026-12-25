# Anthropic Binding

The openHAB Anthropic Binding allows openHAB to communicate with the Claude family of large language models (LLM) from Anthropic.

This binding provides the following features:

- Control openHAB with natural language commands: turn on the lights, control the TV or check the status of the garage door.
- Multi-language support: issue commands and ask questions in almost any language.
- Chat with an LLM: ask questions and receive informational responses.

## Supported Things

The binding supports a single Thing type `account`, which corresponds to the Anthropic account that is used for the integration.

## Discovery

Discovery is not supported.
Things must be added manually.

## Thing Configuration

The `account` Thing requires an API key, which can be created in the [Claude Console](https://platform.claude.com/settings/keys).

| Name                   | Type    | Description                                                                                                                                   | Default         | Required | Advanced |
|------------------------|---------|-----------------------------------------------------------------------------------------------------------------------------------------------|-----------------|----------|----------|
| apiKey                 | text    | The API key to authenticate against the Anthropic API.                                                                                        | N/A             | yes      | no       |
| model                  | text    | The model to use ([Models](https://platform.claude.com/docs/en/about-claude/models/overview), [Pricing](https://claude.com/pricing#api)).     | claude-opus-5-5 | no       | no       |
| effort                 | text    | How much effort the model spends on thinking and on its answer (`low`, `medium`, `high`, `xhigh`, `max`). Empty uses the model's default.     | low             | no       | no       |
| maxTokens              | integer | The maximum number of tokens to generate in a response, including thinking.                                                                   | 16000           | no       | yes      |
| maxModelTurns          | integer | The maximum number of interaction turns with the model allowed in a single request to prevent infinite loops and excess resource usage.       | 10              | no       | yes      |
| interpretationTimeout  | integer | The maximum time in seconds for answering one request to the human language interpreter, including all model turns and tool calls.            | 60              | no       | yes      |
| confirmMultipleDevices | boolean | Asks before sending commands that would control more than one device in one request, counting every device of a group.                        | true            | no       | yes      |
| confirmLightsAbove     | integer | Commands that only reach lights are sent without asking up to this number of lights; above it, or with other devices, the user is asked.      | 15              | no       | yes      |
| blockUnlocking         | boolean | Refuses commands that could open or unlock doors, locks, gates and garage doors; locking and closing stay allowed.                            | true            | no       | yes      |
| thinking               | boolean | Lets the model think before it answers. Turn it off for faster answers, and for older models without adaptive thinking, such as Haiku 4.5.    | true            | no       | yes      |
| refusalFallback        | boolean | When the model declines a request for safety reasons, lets the API retry it on a fallback model. Models that don't accept it are detected.    | true            | no       | yes      |
| requestTimeout         | integer | Timeout in seconds for API requests.                                                                                                          | 60              | no       | yes      |

The model can be selected from the list of models available to the API key, or entered manually.
For a voice assistant, a faster and cheaper model such as `claude-haiku-5-5` is a good choice; larger models handle complex requests better.
Lower effort makes answers faster and cheaper, which suits most smart home commands.

## Channels

The `account` Thing comes with a `chat` channel of type `chat` and a `status` trigger channel by default.

The `status` trigger channel fires `THINKING:<conversation ID>` (or `THINKING` without a conversation ID) when the interpreter sends a request again with thinking because the model asked for time to think, so that a rule can tell the user to wait.
It fires at most once per request.
Additional channels can be added to the Thing, allowing different models and parameters for each channel.

Channels of type `chat` take the following configuration parameters:

| Name          | Type    | Description                                                                   | Required | Advanced |
|---------------|---------|-------------------------------------------------------------------------------|----------|----------|
| model         | text    | The model to use for the responses, overriding the Thing configuration.       | no       | no       |
| systemMessage | text    | The system message helps set the behavior of the assistant.                   | no       | no       |
| effort        | text    | The effort level, overriding the Thing configuration.                         | no       | yes      |
| maxTokens     | integer | The maximum number of tokens to generate, overriding the Thing configuration. | no       | yes      |

The channel configuration defaults to the [Thing configuration](#thing-configuration), except for `systemMessage`, which defaults to _You are a helpful assistant._

## Thing Actions

The binding provides actions to interact with the Anthropic API directly from rules.
The first parameter when retrieving actions must always be `anthropic` and the second must be the full Thing UID of the Anthropic account.

You can retrieve the actions as follows:

:::: tabs

::: tab DSL

```java
val anthropicActions = getActions("anthropic", "anthropic:account:myaccount")
```

:::

::: tab JS

```javascript
var anthropicActions = actions.thingActions("anthropic", "anthropic:account:myaccount");
```

:::

::::

### Available Actions

The `account` Thing provides the following actions:

| Action Signature                                                                                                           | Return Type | Description                                                                                                                                                 |
|----------------------------------------------------------------------------------------------------------------------------|-------------|-------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `sendMessage(String prompt)`                                                                                               | `String`    | Sends a prompt using the Thing's configured model and parameters, and returns the response text, or `null` if the request failed.                           |
| `sendMessage(String prompt, String model)`                                                                                 | `String`    | Sends a prompt using the specified model, and returns the response text, or `null` if the request failed.                                                   |
| `sendMessage(String prompt, String model, String systemMessage, String effort, Integer maxTokens, Integer requestTimeout)` | `String`    | Sends a prompt with detailed settings (null values fall back to the [Thing configuration](#thing-configuration)), and returns the response text, or `null`. |

### Examples

:::: tabs

::: tab DSL

```java
val anthropicActions = getActions("anthropic", "anthropic:account:myaccount")

// 1. Simple sendMessage
val response1 = anthropicActions.sendMessage("What is the capital of France?")
logInfo("Anthropic", "Response 1: " + response1)

// 2. sendMessage with model override
val response2 = anthropicActions.sendMessage("Write a poem about openHAB.", "claude-haiku-5-5")
logInfo("Anthropic", "Response 2: " + response2)

// 3. sendMessage with custom parameters (use null for default values)
val response3 = anthropicActions.sendMessage(
    "How does electricity work?",
    "claude-sonnet-5-5",
    "Explain it to a 5-year-old.", // system message
    "medium", // effort
    2000,     // maxTokens
    120       // requestTimeout
)
logInfo("Anthropic", "Response 3: " + response3)
```

:::

::: tab JS

```javascript
const anthropicActions = actions.thingActions("anthropic", "anthropic:account:myaccount");

// 1. Simple sendMessage
const response1 = anthropicActions.sendMessage("What is the capital of France?");
console.info("Anthropic Response 1: " + response1);

// 2. sendMessage with model override
const response2 = anthropicActions.sendMessage("Write a poem about openHAB.", "claude-haiku-5-5");
console.info("Anthropic Response 2: " + response2);

// 3. sendMessage with custom parameters (use null for default values)
const response3 = anthropicActions.sendMessage(
    "How does electricity work?",
    "claude-sonnet-5-5",
    "Explain it to a 5-year-old.", // system message
    "medium", // effort
    2000,     // maxTokens
    120       // requestTimeout
);
console.info("Anthropic Response 3: " + response3);
```

:::

::::

## Human Language Interpreter

Each `account` Thing registers its own human language interpreter, named _Anthropic Claude (Thing label)_ with the ID `anthropic_<thingId>` (with any `-` in the Thing ID replaced by `_`).

To configure it as default, go to _Settings_ → _Voice_ and select it as the default human language interpreter.

In that place, you can also configure the system prompt used to instruct the LLM on how to process the user's input.
The model, effort, maximum tokens, maximum model turns and interpretation timeout can be configured in the Thing configuration.

The interpreter lets Claude use the tools openHAB provides, for example to find Items, read their state and send commands.
When thinking is enabled, a summary of the model's reasoning is added to the conversation.
Turning `thinking` off makes answers to simple requests faster, at the price of less care with complicated ones; models that always think, such as Claude Opus 5.5, ignore the setting.
Requests use prompt caching, which lowers the cost of repeated requests with the same system prompt and tools, also across conversations and voice satellites.
The interpreter keeps no history of its own: follow-ups such as "switch it off again" or the answer to a question such as "Which car?" only work within a conversation that openHAB keeps.
openHAB keeps the history of the Main UI chat and of each voice dialog, for example a voice satellite, until the dialog or openHAB restarts.
Clients that call the REST API, such as Siri shortcuts or scripts, have to name a conversation, for example `/rest/voice/interpreters?conversation=siri-uli`; without one, every request starts from scratch.

With `confirmMultipleDevices`, the interpreter holds back commands that would control more than one device within one request, counting every device of a group, and asks first.
openHAB words the question from the held back commands, for example "This would switch off 8 lights. Should I go ahead?", so that a "yes" can only send what was asked about.
If Claude asks whether to go ahead without naming the commands, the interpreter requests them from Claude first.
This protects against misheard voice commands, such as "the whole light" instead of "the hall light", switching many devices.
Commands that only reach lights are sent without asking up to `confirmLightsAbove` lights (15 by default), so that "turn off the Salon lights" works at once, while "the whole light" for the entire house still asks.
A light is a switch, dimmer or color Item that is tagged or named as a light, or is in a switch, dimmer or color group named after lights; appliances such as a coffee maker never count.
The confirmation must come with the next request ("Yes", but not another question) within 2 minutes; then Claude sends the same commands again.

With `blockUnlocking`, the interpreter refuses any command that could open or unlock a door, lock, gate or garage door, so that a misheard sentence such as "Hey, open up!" cannot let anybody in.
Locking, closing and stopping such devices stay allowed.
Devices are recognized by the door, lock and gate tags of the semantic model on the Item or its groups, or by words such as door, lock, gate or opener in the Item's name or label.
Lights, cameras and appliance signals are left out, even when they are named after a door.
A command to a group is refused if any of its members is such a device.
To block an Item for all interpreters, set its voice permission to read-only in openHAB instead.

openHAB adds all Items the user can access to the system prompt, so with many Items each request is large.
On large installations, consider a smaller model such as `claude-sonnet-5-5` or `claude-haiku-5-5` to reduce cost.

When thinking is off, the model can call the built-in `request-thinking` tool if a request needs reasoning, calculation or planning.
The request is then sent again with adaptive thinking at medium effort, and the interpretation may take up to 80 seconds.
Simple requests stay as fast as before.

### Additional Tools

The add-on provides these tools to all human language interpreters, in addition to the ones openHAB provides:

| Tool                      | Description                                                                                                      |
|---------------------------|------------------------------------------------------------------------------------------------------------------|
| `item-get-states`         | Gets the states of several Items, or of all members of a group, in one call, optionally only those in one state. |
| `item-schedule-command`   | Sends a command to an Item later, after a duration, at a date and time or at the next occurrence of a time.      |
| `item-scheduled-commands` | Lists the scheduled commands, or cancels one or all of them.                                                     |

Scheduled commands are kept in memory: they are lost when openHAB or the add-on restarts.
At most 50 commands can be scheduled, at most 7 days ahead.
The Item's voice permission is checked when a command is scheduled, and again when it is sent.

If the Anthropic API rejects a request, for example because the account's credit balance is too low, the interpreter answers with a short sentence that is suitable for voice output.
The API's error message is logged, and the Thing goes `OFFLINE` with that message. It returns to `ONLINE` with the next successful request.

If a tool refuses a call, for example a command to an Item that is read-only for voice control, the interpreter does not stop with an error. The model is told the call isn't possible and explains that to the user.

For more information on human language interpreters, refer to the [Voice documentation](/docs/configuration/multimedia.html#human-language-interpreter).

## Full Example

### Thing Configuration

```java
Thing anthropic:account:myaccount [apiKey="sk-ant-xxx", model="claude-haiku-5-5", effort="low", maxTokens=16000, maxModelTurns=10, requestTimeout=60] {
  Channels:
    Type chat : chat "Chat" [model="claude-haiku-5-5", systemMessage="You are a helpful assistant."]
}
```

Additional channels of type `chat` can be added to the Thing.

### Item Configuration

```java
String ClaudeChat "Claude Chat" { channel="anthropic:account:myaccount:chat" }
```
