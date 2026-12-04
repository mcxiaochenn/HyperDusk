export interface ChannelRelease {
  versionName: string;
  versionCode: number;
  gitHash: string;
  buildTime: string;
  fileName: string;
  downloadUrl: string;
  sha256?: string;
  sizeBytes?: number;
  changelog?: string;
  releasePageUrl?: string;
}

export interface UpdatesManifest {
  schemaVersion: number;
  updatedAt?: string;
  channels: {
    stable?: ChannelRelease | null;
    ci?: ChannelRelease | null;
  };
}
