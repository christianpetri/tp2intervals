export class ConfigData {
  config: { [id: string]: string | boolean | null; }


  constructor(config: { [id: string]: string; }) {
    this.config = {}
    Object.keys(config).forEach(key => {
      if (config[key] === '' || config[key] === null || config[key] === undefined) {
        this.config[key] = null
      } else if (config[key] === 'true') {
        this.config[key] = true
      } else if (config[key] === 'false') {
        this.config[key] = false
      } else {
        this.config[key] = config[key]
      }
    })
  }

  hasConfiguredPlatform(): boolean {
    const hasValue = (key: string) => {
      const value = this.config[key]
      return typeof value === 'string' && value.trim().length > 0
    }
    return (hasValue('intervals.api-key') && hasValue('intervals.athlete-id')) ||
      hasValue('trainer-road.auth-cookie') || hasValue('training-peaks.auth-cookie')
  }
}
