/** Same shape as BotConfig on the server. */
export interface BotField {
  name: string;
  value: string;
  inline: boolean;
}

export interface BotEmbed {
  title: string;
  url: string;
  description: string;
  color: number;
  authorName: string;
  authorIcon: string;
  thumbnail: string;
  image: string;
  footer: string;
  footerIcon: string;
  timestamp: boolean;
  fields: BotField[];
}

export interface BotMessage {
  content: string;
  embeds: BotEmbed[];
}

export type ButtonStyle = "primary" | "secondary" | "success" | "danger";

export interface BotButton {
  label: string;
  emoji: string;
  style: ButtonStyle;
}

export interface Question {
  label: string;
  placeholder: string;
  paragraph: boolean;
  required: boolean;
}

export interface TicketCategory extends BotButton {
  id: string;
  description: string;
  questions: Question[];
}

export interface RoleButton extends BotButton {
  role: string;
}

export interface RoleMenu {
  id: string;
  name: string;
  channel: string;
  messageId: string;
  message: BotMessage;
  single: boolean;
  buttons: RoleButton[];
}

export interface BotCommand {
  name: string;
  description: string;
  ephemeral: boolean;
  response: BotMessage;
}

export interface LinkButton {
  label: string;
  emoji: string;
  url: string;
}

export interface Post {
  id: string;
  name: string;
  channel: string;
  messageId: string;
  message: BotMessage;
  links: LinkButton[];
}

export interface BotConfig {
  welcome: {
    enabled: boolean;
    channel: string;
    message: BotMessage;
    dm: boolean;
    dmMessage: BotMessage;
    roles: string[];
    goodbyeEnabled: boolean;
    goodbyeChannel: string;
    goodbye: BotMessage;
  };
  tickets: {
    enabled: boolean;
    panelChannel: string;
    panelMessageId: string;
    panel: BotMessage;
    parent: string;
    supportRoles: string[];
    pingRoles: string[];
    maxOpenPerUser: number;
    nameFormat: string;
    opened: BotMessage;
    claimButton: boolean;
    userMayClose: boolean;
    logChannel: string;
    transcriptToUser: boolean;
    categories: TicketCategory[];
  };
  roleMenus: RoleMenu[];
  commands: BotCommand[];
  messages: Post[];
  features: Record<string, { enabled: boolean; options: Record<string, unknown> }>;
}

export interface DiscordRole {
  id: string;
  name: string;
  color: number;
}

export interface DiscordChannel {
  id: string;
  name: string;
  type: "text" | "category" | "voice";
  parent: string;
}

export interface GuildData {
  roles: DiscordRole[] | null;
  channels: DiscordChannel[] | null;
  guildName: string;
  botName: string;
}

export const newId = () => Math.random().toString(36).slice(2, 10);

export const emptyEmbed = (): BotEmbed => ({
  title: "",
  url: "",
  description: "",
  color: 0x5865f2,
  authorName: "",
  authorIcon: "",
  thumbnail: "",
  image: "",
  footer: "",
  footerIcon: "",
  timestamp: false,
  fields: [],
});
