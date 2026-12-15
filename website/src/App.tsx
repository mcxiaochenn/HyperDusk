import { useEffect, useState } from 'react'
import {
  Check,
  Copy,
  Download,
  ExternalLink,
  Flashlight,
  FlaskConical,
  GitBranch,
  Globe,
  Hand,
  Layers,
  Moon,
  Palette,
  ShieldCheck,
  Sparkles,
  Sun,
  Terminal,
  Zap,
} from 'lucide-react'
import type { ChannelRelease, UpdateChannel, UpdatesManifest } from './types/updates'

const GITHUB_REPO = 'https://github.com/mcxiaochenn/HyperDusk'
const GITHUB_RELEASES = `${GITHUB_REPO}/releases`
const BLOG_URL = 'https://blog.mcxiaochen.top'

const FEATURES = [
  {
    icon: Hand,
    title: '桌面单手图标下沉手势',
    desc: '在 HyperOS 4 桌面与已展开文件夹内贴边上滑，当前页图标与大小文件夹按 120fps 物理弹簧与原生硬件流光玻璃聚拢至拇指区，松手即开。',
    tag: 'HyperOS 4 · 120fps',
  },
  {
    icon: Flashlight,
    title: '系统快捷手势扩展',
    desc: '适配 HyperOS 安全核心与系统框架，支持音量上键双击与背部轻敲手势自由触发常用快捷操作。',
    tag: 'libxposed API 102',
  },
  {
    icon: Palette,
    title: '主题商店细节增强',
    desc: '针对系统主题商店导入与交互链路进行轻量级增强，保留原生体验的同时消除不必要限制。',
    tag: 'ThemeManager',
  },
  {
    icon: ShieldCheck,
    title: '三通道统一签名无损切换',
    desc: '稳定版（Release）、预览版（Beta Pre-Release）与开发版（CI）共用同一套正式 Release 签名，支持三通道覆盖切换与大陆 EdgeOne 加速分发。',
    tag: '三通道同签名',
  },
]

const SCOPES = [
  { pkg: 'system', name: '系统框架', role: '手势按键、实时桌面桥接与软重启作用域' },
  { pkg: 'com.android.settings', name: '系统设置', role: '设置入口与手势联动' },
  { pkg: 'com.android.systemui', name: '系统界面', role: '边缘手势监控与图标下沉渲染舞台' },
  { pkg: 'com.miui.securitycore', name: '安全核心', role: '快捷手势与背部敲击宿主' },
  { pkg: 'com.android.thememanager', name: '主题商店', role: '本地主题导入与管理增强' },
  { pkg: 'com.miui.home', name: '系统桌面', role: 'HyperOS 4 桌面布局与原生文件夹联动' },
]

function formatBytes(bytes?: number): string {
  if (!bytes || bytes <= 0) return '待计算'
  const mb = bytes / (1024 * 1024)
  if (mb >= 1) return `${mb.toFixed(2)} MB`
  return `${(bytes / 1024).toFixed(1)} KB`
}

function resolveDownloadHref(downloadUrl: string): string {
  if (downloadUrl.startsWith('http://') || downloadUrl.startsWith('https://')) {
    return downloadUrl
  }
  const clean = downloadUrl.replace(/^\/+/, '')
  return `./${clean}`
}

const CHANNEL_META: Record<
  UpdateChannel,
  {
    title: string
    subtitle: string
    badge: string
    emptyText: string
    emphasize: boolean
  }
> = {
  stable: {
    title: '稳定版 (Stable)',
    subtitle: '更新通道 → 稳定版 · GitHub Release',
    badge: '推荐日常使用',
    emptyText:
      '当前 pages/files/release/ 暂未索引到正式版 Tag；发布无后缀 v* 正式 Tag 后将自动同步，也可先前往 GitHub Releases 查看。',
    emphasize: true,
  },
  beta: {
    title: '预览版 (Beta)',
    subtitle: '更新通道 → 预览版 · Pre-Release',
    badge: '公开测试版',
    emptyText:
      '当前 pages/files/beta/ 暂未索引到预发布 Tag；发布 v*-beta.* Tag 后将作为 GitHub Pre-Release 同步至此，隔离 CI 不稳定改动。',
    emphasize: false,
  },
  ci: {
    title: '开发版 (CI Build)',
    subtitle: '更新通道 → 开发版 · 仅 CI / 加速站',
    badge: '主干最新构建',
    emptyText:
      '当前暂未读取到 CI 构建索引，推送代码到 main 分支后工作流会自动上传至 pages/files/ci/（不进入 GitHub Releases）。',
    emphasize: false,
  },
}

function ChannelCard({
  kind,
  release,
  loading,
}: {
  kind: UpdateChannel
  release?: ChannelRelease | null
  loading: boolean
}) {
  const [copied, setCopied] = useState(false)
  const meta = CHANNEL_META[kind]
  const isStable = kind === 'stable'
  const isBeta = kind === 'beta'

  const handleCopySha = async (sha: string) => {
    try {
      await navigator.clipboard.writeText(sha)
      setCopied(true)
      setTimeout(() => setCopied(false), 1800)
    } catch {
      // ignore clipboard permission issues
    }
  }

  return (
    <div className="glass-card glass-card-interactive flex flex-col justify-between p-6 md:p-7">
      <div>
        <div className="flex items-center justify-between gap-3">
          <div className="flex items-center gap-2.5">
            <span
              className="inline-flex h-9 w-9 shrink-0 items-center justify-center rounded-xl"
              style={{
                background: 'var(--accent-subtle)',
                color: 'var(--accent)',
              }}
            >
              {isStable ? (
                <ShieldCheck className="h-5 w-5" />
              ) : isBeta ? (
                <FlaskConical className="h-5 w-5" />
              ) : (
                <Zap className="h-5 w-5" />
              )}
            </span>
            <div>
              <h3
                className="text-lg font-bold tracking-tight"
                style={{ fontFamily: 'var(--font-display)', color: 'var(--foreground)' }}
              >
                {meta.title}
              </h3>
              <p className="text-xs" style={{ color: 'var(--foreground-muted)' }}>
                {meta.subtitle}
              </p>
            </div>
          </div>

          <span
            className="shrink-0 rounded-full px-3 py-1 text-xs font-semibold"
            style={{
              background: isStable || isBeta ? 'var(--accent-subtle)' : 'var(--surface-2)',
              color: isStable || isBeta ? 'var(--accent)' : 'var(--foreground-secondary)',
              border: '1px solid var(--glass-border)',
            }}
          >
            {meta.badge}
          </span>
        </div>

        <hr className="dashed-divider my-5" />

        {loading ? (
          <div className="space-y-3 py-3 text-sm" style={{ color: 'var(--foreground-muted)' }}>
            <div className="h-6 w-40 animate-pulse rounded-lg" style={{ background: 'var(--surface-2)' }} />
            <div className="h-4 w-56 animate-pulse rounded-lg" style={{ background: 'var(--surface-2)' }} />
          </div>
        ) : release ? (
          <div className="space-y-4">
            <div className="flex flex-wrap items-baseline justify-between gap-2">
              <div className="flex items-baseline gap-2.5">
                <span
                  className="font-mono text-2xl font-bold tracking-tight"
                  style={{ color: 'var(--foreground)' }}
                >
                  v{release.versionName}
                </span>
                <span
                  className="font-mono rounded-md px-2 py-0.5 text-xs"
                  style={{
                    background: 'var(--surface-2)',
                    color: 'var(--accent)',
                    border: '1px solid var(--border)',
                  }}
                >
                  #{release.versionCode} ·{' '}
                  {release.gitHash ? (
                    <a
                      href={`https://github.com/mcxiaochenn/HyperDusk/commit/${release.gitHash}`}
                      target="_blank"
                      rel="noreferrer"
                      className="underline decoration-dotted underline-offset-2 transition-opacity hover:opacity-80"
                    >
                      {release.gitHash}
                    </a>
                  ) : (
                    'HEAD'
                  )}
                </span>
              </div>
              <span className="text-xs font-medium" style={{ color: 'var(--foreground-secondary)' }}>
                {formatBytes(release.sizeBytes)}
              </span>
            </div>

            <div
              className="space-y-2 rounded-2xl p-3.5 text-xs"
              style={{
                background: 'var(--surface-2)',
                border: '1px solid var(--border-subtle)',
              }}
            >
              <div className="flex items-center justify-between gap-2">
                <span style={{ color: 'var(--foreground-muted)' }}>安装包文件名</span>
                <code className="truncate font-mono" style={{ color: 'var(--foreground)' }}>
                  {release.fileName}
                </code>
              </div>
              <div className="flex items-center justify-between gap-2">
                <span style={{ color: 'var(--foreground-muted)' }}>构建时间</span>
                <span className="font-mono" style={{ color: 'var(--foreground-secondary)' }}>
                  {release.buildTime || '自动同步'}
                </span>
              </div>
              {release.sha256 ? (
                <div className="flex items-center justify-between gap-2">
                  <span style={{ color: 'var(--foreground-muted)' }}>SHA-256</span>
                  <button
                    type="button"
                    onClick={() => handleCopySha(release.sha256!)}
                    className="inline-flex cursor-pointer items-center gap-1.5 font-mono transition-opacity hover:opacity-80"
                    style={{ color: 'var(--accent)' }}
                    title="点击复制完整 SHA-256"
                  >
                    <span>
                      {release.sha256.slice(0, 10)}…{release.sha256.slice(-8)}
                    </span>
                    {copied ? <Check className="h-3.5 w-3.5" /> : <Copy className="h-3.5 w-3.5" />}
                  </button>
                </div>
              ) : null}
            </div>

            {release.changelog ? (
              <p
                className="line-clamp-3 text-sm leading-relaxed"
                style={{ color: 'var(--foreground-secondary)' }}
              >
                {release.changelog}
              </p>
            ) : null}
          </div>
        ) : (
          <div
            className="rounded-2xl p-4 text-sm leading-relaxed"
            style={{
              background: 'var(--surface-2)',
              color: 'var(--foreground-secondary)',
              border: '1px dashed var(--glass-border)',
            }}
          >
            {meta.emptyText}
          </div>
        )}
      </div>

      <div className="mt-6 flex flex-wrap items-center gap-3">
        {release ? (
          <a
            href={resolveDownloadHref(release.downloadUrl)}
            download={release.fileName}
            className="inline-flex flex-1 items-center justify-center gap-2 rounded-xl px-4 py-2.5 text-sm font-semibold transition-all hover:brightness-105"
            style={{
              background: isStable ? 'var(--accent)' : 'var(--surface-3)',
              color: isStable ? 'oklch(0.99 0.002 170)' : 'var(--foreground)',
              border: isStable ? 'none' : '1px solid var(--glass-border)',
            }}
          >
            <Download className="h-4 w-4" />
            <span>直接下载 APK</span>
          </a>
        ) : (
          <a
            href={GITHUB_RELEASES}
            target="_blank"
            rel="noreferrer"
            className="inline-flex flex-1 items-center justify-center gap-2 rounded-xl px-4 py-2.5 text-sm font-semibold transition-all hover:opacity-90"
            style={{
              background: 'var(--surface-2)',
              color: 'var(--foreground)',
              border: '1px solid var(--glass-border)',
            }}
          >
            <ExternalLink className="h-4 w-4" />
            <span>前往 GitHub Releases</span>
          </a>
        )}

        {release?.releasePageUrl ? (
          <a
            href={release.releasePageUrl}
            target="_blank"
            rel="noreferrer"
            className="inline-flex items-center justify-center gap-1.5 rounded-xl px-3.5 py-2.5 text-sm font-medium transition-colors"
            style={{
              background: 'var(--surface-2)',
              color: 'var(--foreground-secondary)',
              border: '1px solid var(--border)',
            }}
          >
            <GitBranch className="h-4 w-4" />
            <span>详情</span>
          </a>
        ) : null}
      </div>
    </div>
  )
}

export default function App() {
  const [dark, setDark] = useState<boolean>(() =>
    typeof document !== 'undefined' ? document.documentElement.classList.contains('dark') : false,
  )
  const [manifest, setManifest] = useState<UpdatesManifest | null>(null)
  const [loadingManifest, setLoadingManifest] = useState(true)

  useEffect(() => {
    let active = true
    fetch(`./files/updates.json?t=${Math.floor(Date.now() / 60000)}`)
      .then((res) => (res.ok ? res.json() : null))
      .then((data: UpdatesManifest | null) => {
        if (active && data) setManifest(data)
      })
      .catch(() => {
        // local preview before first pages deployment
      })
      .finally(() => {
        if (active) setLoadingManifest(false)
      })
    return () => {
      active = false
    }
  }, [])

  const toggleTheme = () => {
    const next = !dark
    setDark(next)
    document.documentElement.classList.toggle('dark', next)
    try {
      localStorage.setItem('hyperdusk-theme', next ? 'dark' : 'light')
    } catch {
      // ignore storage errors
    }
  }

  const stableRelease = manifest?.channels?.stable ?? null
  const betaRelease = manifest?.channels?.beta ?? null
  const ciRelease = manifest?.channels?.ci ?? null
  const primaryRelease = stableRelease ?? betaRelease ?? ciRelease

  return (
    <div className="relative min-h-dvh">
      <div className="dusk-backdrop" aria-hidden="true" />

      {/* 顶部悬浮胶囊导航栏（呼应 blog.mcxiaochen.top 胶囊玻璃导航） */}
      <header className="sticky top-3 z-50 mx-auto max-w-6xl px-4">
        <div className="glass-pill flex h-14 items-center justify-between px-4 md:px-6">
          <a href="#" className="flex items-center gap-2.5 text-decoration-none">
            <img
              src="./logo.png"
              alt="HyperDusk Logo"
              className="h-8 w-8 rounded-lg object-cover shadow-sm"
            />
            <span
              className="text-base font-bold tracking-tight"
              style={{ fontFamily: 'var(--font-display)', color: 'var(--foreground)' }}
            >
              HyperDusk
            </span>
            <span
              className="hidden rounded-full px-2 py-0.5 text-[11px] font-semibold sm:inline-flex"
              style={{ background: 'var(--accent-subtle)', color: 'var(--accent)' }}
            >
              API 102
            </span>
          </a>

          <nav className="hidden items-center gap-1 text-sm md:flex">
            {[
              { label: '下载中心', href: '#downloads' },
              { label: '核心特性', href: '#features' },
              { label: '作用域说明', href: '#scopes' },
            ].map((item) => (
              <a
                key={item.href}
                href={item.href}
                className="rounded-xl px-3.5 py-1.5 font-medium transition-colors hover:opacity-85"
                style={{ color: 'var(--foreground-secondary)' }}
              >
                {item.label}
              </a>
            ))}
          </nav>

          <div className="flex items-center gap-2">
            <a
              href={BLOG_URL}
              target="_blank"
              rel="noreferrer"
              className="hidden items-center gap-1.5 rounded-xl px-3 py-1.5 text-xs font-medium sm:inline-flex"
              style={{
                background: 'var(--surface-2)',
                color: 'var(--foreground-secondary)',
                border: '1px solid var(--border)',
              }}
            >
              <Globe className="h-3.5 w-3.5" style={{ color: 'var(--accent)' }} />
              <span>辰渊尘の博客</span>
            </a>

            <a
              href={GITHUB_REPO}
              target="_blank"
              rel="noreferrer"
              className="inline-flex items-center gap-1.5 rounded-xl px-3 py-1.5 text-xs font-medium"
              style={{
                background: 'var(--surface-2)',
                color: 'var(--foreground)',
                border: '1px solid var(--border)',
              }}
            >
              <GitBranch className="h-3.5 w-3.5" style={{ color: 'var(--accent)' }} />
              <span>GitHub</span>
            </a>

            <button
              type="button"
              onClick={toggleTheme}
              aria-label="切换浅色或深色主题"
              className="inline-flex h-9 w-9 cursor-pointer items-center justify-center rounded-xl transition-colors"
              style={{
                background: 'var(--surface-2)',
                color: 'var(--foreground-secondary)',
                border: '1px solid var(--border)',
              }}
            >
              {dark ? <Sun className="h-4 w-4" /> : <Moon className="h-4 w-4" />}
            </button>
          </div>
        </div>
      </header>

      <main className="mx-auto max-w-6xl space-y-16 px-4 pt-12 pb-20 md:pt-16">
        {/* Hero */}
        <section className="glass-card relative overflow-hidden p-7 md:p-11">
          <div className="grid items-center gap-8 md:grid-cols-[1.3fr_0.9fr]">
            <div className="space-y-5">
              <div
                className="inline-flex items-center gap-2 rounded-full px-3.5 py-1 text-xs font-semibold"
                style={{
                  background: 'var(--accent-subtle)',
                  color: 'var(--accent)',
                  border: '1px solid oklch(from var(--accent) l c h / 0.25)',
                }}
              >
                <Sparkles className="h-3.5 w-3.5" />
                <span>原生 HyperOS 增强 · 统一签名无缝切换 · EdgeOne CDN 就绪</span>
              </div>

              <h1
                className="text-3xl leading-tight font-bold tracking-tight md:text-5xl"
                style={{ fontFamily: 'var(--font-display)', color: 'var(--foreground)' }}
              >
                轻盈、克制、原生的
                <br />
                <span style={{ color: 'var(--accent)' }}>HyperOS</span> 系统扩展模块
              </h1>

              <p
                className="max-w-xl text-base leading-relaxed md:text-lg"
                style={{ color: 'var(--foreground-secondary)' }}
              >
                HyperDusk 基于新版 libxposed API 102 与纯原生 MIUIX 界面构建，提供单手图标下沉、系统手势扩展、主题导入优化与稳定/预览/CI 三通道应用内自动更新。
              </p>

              <div className="flex flex-wrap items-center gap-3 pt-1">
                {primaryRelease ? (
                  <a
                    href={resolveDownloadHref(primaryRelease.downloadUrl)}
                    download={primaryRelease.fileName}
                    className="inline-flex items-center gap-2 rounded-2xl px-5 py-3 text-sm font-semibold shadow-sm transition-all hover:brightness-105"
                    style={{
                      background: 'var(--accent)',
                      color: 'oklch(0.99 0.002 170)',
                    }}
                  >
                    <Download className="h-4 w-4" />
                    <span>
                      立即下载{' '}
                      {stableRelease
                        ? `v${stableRelease.versionName}`
                        : betaRelease
                          ? `v${betaRelease.versionName}`
                          : `CI #${primaryRelease.versionCode}`}
                    </span>
                  </a>
                ) : (
                  <a
                    href={GITHUB_RELEASES}
                    target="_blank"
                    rel="noreferrer"
                    className="inline-flex items-center gap-2 rounded-2xl px-5 py-3 text-sm font-semibold shadow-sm transition-all hover:brightness-105"
                    style={{
                      background: 'var(--accent)',
                      color: 'oklch(0.99 0.002 170)',
                    }}
                  >
                    <Download className="h-4 w-4" />
                    <span>前往 GitHub Releases 下载</span>
                  </a>
                )}

                <a
                  href="#downloads"
                  className="inline-flex items-center gap-2 rounded-2xl px-5 py-3 text-sm font-semibold transition-colors"
                  style={{
                    background: 'var(--surface-2)',
                    color: 'var(--foreground)',
                    border: '1px solid var(--glass-border)',
                  }}
                >
                  <Layers className="h-4 w-4" style={{ color: 'var(--accent)' }} />
                  <span>对比三通道版本</span>
                </a>
              </div>
            </div>

            {/* 右侧状态预览卡 */}
            <div
              className="space-y-3 rounded-3xl p-5"
              style={{
                background: 'var(--surface-1)',
                border: '1px solid var(--glass-border)',
                boxShadow: 'var(--shadow-md)',
              }}
            >
              <div className="flex items-center gap-3">
                <img
                  src="./logo.png"
                  alt="HyperDusk"
                  className="h-12 w-12 rounded-2xl object-cover shadow-sm"
                />
                <div>
                  <div className="font-bold" style={{ color: 'var(--foreground)' }}>
                    com.mcxiaochen.hyperdusk
                  </div>
                  <div className="text-xs" style={{ color: 'var(--foreground-muted)' }}>
                    AGPL-3.0 开源 · Android 17+ (SDK 37)
                  </div>
                </div>
              </div>

              <hr className="dashed-divider" />

              <dl className="space-y-2.5 text-xs">
                <div className="flex items-center justify-between">
                  <dt style={{ color: 'var(--foreground-muted)' }}>中国大陆分发节点</dt>
                  <dd className="font-mono font-semibold" style={{ color: 'var(--accent)' }}>
                    hyperdusk.mcxiaochen.top
                  </dd>
                </div>
                <div className="flex items-center justify-between">
                  <dt style={{ color: 'var(--foreground-muted)' }}>全球 CI 源</dt>
                  <dd className="font-mono" style={{ color: 'var(--foreground-secondary)' }}>
                    GitHub pages /files/ci
                  </dd>
                </div>
                <div className="flex items-center justify-between">
                  <dt style={{ color: 'var(--foreground-muted)' }}>全球稳定 / 预览源</dt>
                  <dd className="font-mono" style={{ color: 'var(--foreground-secondary)' }}>
                    GitHub Release / Pre-Release
                  </dd>
                </div>
                <div className="flex items-center justify-between">
                  <dt style={{ color: 'var(--foreground-muted)' }}>索引更新时间</dt>
                  <dd className="font-mono" style={{ color: 'var(--foreground-secondary)' }}>
                    {manifest?.updatedAt || '跟随 CI 自动更新'}
                  </dd>
                </div>
              </dl>
            </div>
          </div>
        </section>

        {/* 下载中心 */}
        <section id="downloads" className="space-y-5">
          <div className="flex flex-wrap items-end justify-between gap-3">
            <div>
              <h2
                className="text-2xl font-bold tracking-tight"
                style={{ fontFamily: 'var(--font-display)', color: 'var(--foreground)' }}
              >
                下载中心 · 三通道分发
              </h2>
              <p className="mt-1 text-sm" style={{ color: 'var(--foreground-secondary)' }}>
                稳定版与预览版进入 GitHub Releases（预览版标记为 Pre-Release），开发版仅存于 CI 与本加速站 <code className="font-mono">/files/</code>；三通道签名完全一致。
              </p>
            </div>
            <span
              className="font-mono rounded-full px-3 py-1 text-xs"
              style={{
                background: 'var(--surface-2)',
                color: 'var(--foreground-secondary)',
                border: '1px solid var(--border)',
              }}
            >
              manifest: ./files/updates.json
            </span>
          </div>

          <div className="grid gap-5 lg:grid-cols-3">
            <ChannelCard kind="stable" release={stableRelease} loading={loadingManifest} />
            <ChannelCard kind="beta" release={betaRelease} loading={loadingManifest} />
            <ChannelCard kind="ci" release={ciRelease} loading={loadingManifest} />
          </div>
        </section>

        {/* 核心特性 */}
        <section id="features" className="space-y-5">
          <div>
            <h2
              className="text-2xl font-bold tracking-tight"
              style={{ fontFamily: 'var(--font-display)', color: 'var(--foreground)' }}
            >
              核心特性与工程架构
            </h2>
            <p className="mt-1 text-sm" style={{ color: 'var(--foreground-secondary)' }}>
              沿袭 Dusklight 的轻量与透亮哲学，剔除冗余依赖，聚焦稳定高频的 HyperOS 增强能力。
            </p>
          </div>

          <div className="grid gap-4 sm:grid-cols-2">
            {FEATURES.map((item) => {
              const Icon = item.icon
              return (
                <article key={item.title} className="glass-card glass-card-interactive p-6">
                  <div className="flex items-start justify-between gap-3">
                    <div
                      className="inline-flex h-10 w-10 items-center justify-center rounded-xl"
                      style={{ background: 'var(--accent-subtle)', color: 'var(--accent)' }}
                    >
                      <Icon className="h-5 w-5" />
                    </div>
                    <span
                      className="font-mono rounded-full px-2.5 py-0.5 text-[11px]"
                      style={{
                        background: 'var(--surface-2)',
                        color: 'var(--foreground-secondary)',
                        border: '1px solid var(--border-subtle)',
                      }}
                    >
                      {item.tag}
                    </span>
                  </div>
                  <h3
                    className="mt-4 text-base font-bold"
                    style={{ fontFamily: 'var(--font-display)', color: 'var(--foreground)' }}
                  >
                    {item.title}
                  </h3>
                  <p className="mt-2 text-sm leading-relaxed" style={{ color: 'var(--foreground-secondary)' }}>
                    {item.desc}
                  </p>
                </article>
              )
            })}
          </div>
        </section>

        {/* 作用域与激活 */}
        <section id="scopes" className="glass-card p-6 md:p-8">
          <div className="flex flex-wrap items-center justify-between gap-3">
            <div className="flex items-center gap-2.5">
              <Terminal className="h-5 w-5" style={{ color: 'var(--accent)' }} />
              <h2
                className="text-xl font-bold"
                style={{ fontFamily: 'var(--font-display)', color: 'var(--foreground)' }}
              >
                LSPosed 建议勾选作用域
              </h2>
            </div>
            <span className="text-xs" style={{ color: 'var(--foreground-muted)' }}>
              安装后可在模块「设置 → 重启作用域」一键生效
            </span>
          </div>

          <hr className="dashed-divider my-5" />

          <div className="grid gap-3 sm:grid-cols-2 lg:grid-cols-3">
            {SCOPES.map((scope) => (
              <div
                key={scope.pkg}
                className="rounded-2xl p-3.5"
                style={{
                  background: 'var(--surface-2)',
                  border: '1px solid var(--border-subtle)',
                }}
              >
                <div className="text-sm font-semibold" style={{ color: 'var(--foreground)' }}>
                  {scope.name}
                </div>
                <div className="font-mono mt-0.5 text-xs" style={{ color: 'var(--accent)' }}>
                  {scope.pkg}
                </div>
                <div className="mt-1 text-xs" style={{ color: 'var(--foreground-secondary)' }}>
                  {scope.role}
                </div>
              </div>
            ))}
          </div>
        </section>
      </main>

      <footer
        className="mx-auto max-w-6xl px-4 pb-10 text-xs"
        style={{ color: 'var(--foreground-muted)' }}
      >
        <hr className="dashed-divider mb-6" />
        <div className="flex flex-col items-start justify-between gap-3 sm:flex-row sm:items-center">
          <div>
            © 2026 HyperDusk Contributors · 遵循{' '}
            <a
              href={`${GITHUB_REPO}/blob/main/LICENSE`}
              target="_blank"
              rel="noreferrer"
              className="underline-offset-4 hover:underline"
              style={{ color: 'var(--accent)' }}
            >
              AGPL-3.0
            </a>{' '}
            开源许可
          </div>
          <div className="flex items-center gap-4">
            <a
              href={BLOG_URL}
              target="_blank"
              rel="noreferrer"
              className="underline-offset-4 hover:underline"
              style={{ color: 'var(--foreground-secondary)' }}
            >
              作者博客 · 辰渊尘 (Dusklight 配色)
            </a>
            <a
              href={GITHUB_REPO}
              target="_blank"
              rel="noreferrer"
              className="underline-offset-4 hover:underline"
              style={{ color: 'var(--foreground-secondary)' }}
            >
              GitHub 源码
            </a>
          </div>
        </div>
      </footer>
    </div>
  )
}
