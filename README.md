[![Discord](https://img.shields.io/discord/469625341837836290?style=flat-square&logo=Discord&logoColor=bdc7fc&label=Support%20Discord)](https://zachduda.com/discord?utm=github_badge)  [![Build Status](https://ci.zachduda.com/job/ChatFeelings/badge/icon)](https://ci.zachduda.com/job/ChatFeelings/)

![Alt text](Images/chatfeelingsbanner.png?raw=true "ChatFeelings Banner")
The GitHub open source page for the original feelings Minecraft plugin.

# API
For information on how to use the API, [click here](https://www.spigotmc.org/wiki/chatfeelings-api/).
### Maven:
```[code=xml]
<repository>
      <id>zachduda</id>
      <url>https://maven.zachduda.com/releases</url>
  </repository>
```
```[code=xml]
<dependency>
  <groupId>com.zachduda</groupId>
  <artifactId>chatfeelings</artifactId>
  <version>5.1.0</version>
</dependency>
```

# Spigot

ChatFeelings is a Minecraft plugin for Spigot, Paper and Folia.
Please check out the [Spigot Page](https://www.spigotmc.org/resources/chatfeelings.12987/) for full documentation.

# Custom Feelings
Every feeling has its own file in the `Feelings` folder. To add your own feelings, create a new `.yml` file inside that folder and follow the formatting below. The command name will be pulled from the file's name (`hello.yml` → `/hello`) after a restart or `/cf reload`:

```yaml
Enable: true
Description: "&7Say hello to someone!"   # optional, shown in /feelings
Msgs:
  Sender: "&7You say hello to &f%player%&7!"             # %player% = the target
  Target: "&f%player% &7says hello!"              # %player% = the sender
  Global: "&f%sender% &7said hi to &f%target%&7!"     # used when Global-Feelings is on
Sounds:
  Sound1:
    Name: ENTITY_VILLAGER_YES     # or entity.villager.yes; "None" for no sound
    Volume: 2.0                   # 0 - 10
    Pitch: 1.5                    # 0 - 2
  Sound2:
    Name: None
Particle: hug          # optional: None, or a built-in feeling whose particles to borrow (each has its own)
Violent: false         # optional: gives the target a tiny bit of damage, but never kills
Stats-Label: Hellos   # optional: label used in /cf stats
```

Permissions for `chatfeelings.<name>` (or `chatfeelings.all`) are needed if`General.Use-Feeling-Permissions` is on. 
To disable any message, simply set the message in it's file to `""`.

# Placeholders
Requires [PlaceholderAPI](https://www.spigotmc.org/resources/placeholderapi.6245/) on the server.

| Placeholder | Shows |
| --- | --- |
| `%chatfeelings_total_sent%` | Feelings the player has sent |
| `%chatfeelings_total_hugs%` (or any other feeling) | How many of that feeling they've sent |
| `%chatfeelings_server_total_sent%`, `%chatfeelings_server_total_hugs%` | The same for the whole server |
| `%chatfeelings_incoming_allow%` | Whether they accept feelings (`/cf ignore all`) |
| `%chatfeelings_muted%` | Whether they're muted with `/cf mute` |

# License
This project is licensed under [Creative Commons (CC-BY-NC-4)](https://creativecommons.org/licenses/by-nc/4.0/).
You can do whatever you'd like: just give credit and make sure it's non-commercial.

# Contact Me
If you have any questions or inquiries, you can reach me at [zachduda.com/contact](https://zachduda.com/contact?utm=chatfeelings)

# Metrics
[![ChatFeelings bStats Graph](https://bstats.org/signatures/bukkit/ChatFeelings.svg)](https://bstats.org/plugin/bukkit/ChatFeelings/1376)
