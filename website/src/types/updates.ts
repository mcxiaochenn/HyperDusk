export type UpdateChannel = 'stable' | 'beta' | 'ci'

export interface ChannelRelease {
  versionName: string
  versionCode: number
  gitHash: string
  buildTime: string
  fileName: string
  downloadUrl: string
  sha256?: string
  sizeBytes?: number
  changelog?: string
  releasePageUrl?: string
  prerelease?: boolean
}

export interface UpdatesManifest {
  schemaVersion: number
  updatedAt?: string
  channels: {
    stable?: ChannelRelease | null
    beta?: ChannelRelease | null
    ci?: ChannelRelease | null
  }
}
